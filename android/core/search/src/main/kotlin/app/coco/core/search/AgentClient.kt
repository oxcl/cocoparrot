package app.coco.core.search

import app.coco.core.items.CocoItem
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readUTF8Line
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Someone the person knows by name; sent with one agentic search so the model can find them, never stored. */
@Serializable
data class SearchPerson(val name: String, val addresses: List<String>)

/** Body of `POST <base>/search/agent`. */
@Serializable
data class AgentRequest(val q: String, val tz: String? = null, val people: List<SearchPerson>? = null, val container: String? = null)

/** One result of an agentic search: the real [item], a [preview] of it and what to mark in that preview. */
data class AgentHit(
  val item: CocoItem,
  val preview: String,
  val highlights: List<IntRange>,
  /** The model wrote the preview; otherwise it is a part of the message as it is. */
  val written: Boolean,
)

/** One line of the answer stream. */
sealed interface AgentEvent {
  data class Progress(val text: String) : AgentEvent
  /** Results picked so far, while the search goes on; one that comes again replaces the earlier one. */
  data class Found(val hits: List<AgentHit>) : AgentEvent
  data class Result(val hits: List<AgentHit>, val note: String?, val searches: Int) : AgentEvent
  data class Failure(val code: String, val message: String?) : AgentEvent
}

@Serializable
private data class WireHit(val item: CocoItem, val preview: String = "", val highlights: List<List<Int>> = emptyList(), val written: Boolean = false)

@Serializable
private data class WireResult(val items: List<WireHit> = emptyList(), val note: String? = null, val searches: Int = 0)

/**
 * The stream client of agentic search, the same for every product: `POST <base>/search/agent` answers one JSON object
 * per line (`progress` and `found`…, then one `result` or `error`); blank lines keep the connection alive and unknown types are
 * ignored. Cancelling the caller closes the connection, which stops the run on the server. [path] is relative to the
 * app's core:network client (mail "api/search/agent", messenger "v1/search/agent").
 */
class AgentSearchClient(private val http: HttpClient, private val path: String) {
  /** Runs one search, handing every event to [onEvent]; returns after the last one or when the stream ends. */
  suspend fun run(request: AgentRequest, onEvent: (AgentEvent) -> Unit) {
    http.preparePost(path) {
      setBody(request)
      timeout {
        requestTimeoutMillis = RUN_TIMEOUT_MS
        socketTimeoutMillis = SILENCE_TIMEOUT_MS
      }
    }.execute { response ->
      val body = response.bodyAsChannel()
      while (true) {
        val line = body.readUTF8Line() ?: break
        val event = parse(line) ?: continue
        onEvent(event)
        if (event is AgentEvent.Result || event is AgentEvent.Failure) break
      }
    }
  }

  companion object {
    /** The server gives a run 90 s. */
    const val RUN_TIMEOUT_MS = 100_000L
    /** It sends a blank line every second. */
    const val SILENCE_TIMEOUT_MS = 35_000L

    /** One line as an event, or null for a keep-alive, an unknown type or a line that isn't complete JSON. */
    fun parse(line: String): AgentEvent? {
      if (line.isBlank()) return null
      return runCatching {
        val o: JsonObject = CocoJson.parseToJsonElement(line).jsonObject
        fun text(key: String) = o[key]?.jsonPrimitive?.contentOrNull
        when (text("type")) {
          "progress" -> text("text")?.let { AgentEvent.Progress(it) }
          "error" -> AgentEvent.Failure(text("error") ?: "ai_failed", text("message"))
          "found" -> AgentEvent.Found(CocoJson.decodeFromJsonElement(WireResult.serializer(), o).hits())
          "result" -> {
            val r = CocoJson.decodeFromJsonElement(WireResult.serializer(), o)
            AgentEvent.Result(r.hits(), r.note?.takeIf { it.isNotBlank() }, r.searches)
          }
          else -> null
        }
      }.getOrNull()
    }

    private fun WireResult.hits() = items.distinctBy { it.item.key }.map { it.toHit() }

    /** Ranges are `[start, end)` in UTF-16 units; one that doesn't lie inside the preview is dropped. */
    private fun WireHit.toHit() = AgentHit(
      item,
      preview,
      highlights.filter { it.size == 2 && it[0] >= 0 && it[0] < it[1] && it[1] <= preview.length }.map { it[0] until it[1] },
      written,
    )
  }
}

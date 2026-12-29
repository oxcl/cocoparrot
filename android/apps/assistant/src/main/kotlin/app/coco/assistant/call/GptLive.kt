package app.coco.assistant.call

import android.util.Log
import app.coco.assistant.account.CHATGPT
import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.NAME
import app.coco.assistant.account.refusal
import app.coco.assistant.account.with
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.headers
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.util.UUID

/**
 * A call to GPT Live on the user's ChatGPT plan, the way Codex makes it: one model that hears, decides and speaks. The sound goes over
 * WebRTC ([VoiceLink]); here the call is begun, and what is said in it is followed.
 */
class GptLive(private val http: HttpClient, private val login: ChatGpt) {
  interface Listener {
    /** The other side of the WebRTC connection. */
    suspend fun onAnswer(sdp: String)

    /** A piece of what is being said, and a whole turn. */
    fun onText(mine: Boolean, text: String)
    fun onTurn(mine: Boolean, whole: String)

    /** It hands something over to be done. */
    fun onRequest(id: String, text: String)
  }

  private val outgoing = Channel<JsonObject>(Channel.UNLIMITED)

  /** Tells it what to know but not to say. */
  fun tell(text: String) = split(text).forEach { part ->
    outgoing.trySend(buildJsonObject {
      put("type", "session.context.append")
      put("channel", "commentary")
      text(part)
    })
  }

  /** Something of what it asked for with [request], which it says. */
  fun answer(request: String, text: String) = split(text).forEach { part ->
    outgoing.trySend(buildJsonObject {
      put("type", "delegation.context.append")
      put("delegation_item_id", request)
      put("channel", "speakable")
      text(part)
    })
  }

  /** Lasts as long as the call, once for each of these; cancel it to hang up. */
  suspend fun call(offer: String, instructions: String, listener: Listener) {
    val id = UUID.randomUUID().toString()
    val about = mapOf(
      "originator" to NAME, "openai-alpha" to "quicksilver=v2",
      "session-id" to id, "thread-id" to id, "x-session-id" to id, "voice-session-id" to UUID.randomUUID().toString(),
    )
    val session = buildJsonObject {
      put("sdp", offer)
      putJsonObject("session") {
        put("model", MODEL)
        put("instructions", instructions)
        // OpenAI takes instructions without ever confirming them, so they also open the conversation.
        putJsonArray("initial_items") {
          addJsonObject {
            put("type", "message")
            put("role", "developer")
            text(instructions)
          }
        }
        putJsonObject("delegation") { put("type", "client") }
      }
    }
    var account = emptyMap<String, String>()
    val begun = login.with({ it.status.value == 401 }) { mine ->
      account = mine
      http.post("$CHATGPT/realtime/calls?intent=quicksilver&architecture=avas") {
        headers { (mine + about).forEach { (name, value) -> append(name, value) } }
        contentType(ContentType.Application.Json)
        setBody(session.toString())
      }
    }
    val answer = begun.bodyAsText()
    if (!begun.status.isSuccess()) throw refusal(begun.status.value, answer)
    val call = begun.headers[HttpHeaders.Location]?.substringBefore('?')?.substringAfterLast('/')
    if (call.isNullOrEmpty()) throw IllegalStateException("OpenAI's answer has no call id")
    coroutineScope {
      launch { listener.onAnswer(answer) } // at once: the sound connects meanwhile
      val control = join(call, account + about)
      val telling = launch { for (message in outgoing) control.send(Frame.Text(message.toString())) }
      try {
        for (frame in control.incoming) if (frame is Frame.Text) heard(CocoJson.parseToJsonElement(frame.readText()) as JsonObject, listener)
      } finally {
        withContext(NonCancellable) {
          withTimeoutOrNull(HANG_UP_MS) {
            runCatching {
              control.send(Frame.Text("""{"type":"session.close"}"""))
              control.close()
            }
          }
        }
        telling.cancel()
      }
    }
  }

  /** The call's control socket. It can take a moment to exist. */
  private suspend fun join(call: String, headers: Map<String, String>): WebSocketSession {
    var refused: Exception? = null
    repeat(7) { attempt ->
      if (attempt > 0) delay(100L shl attempt)
      try {
        return http.webSocketSession("wss://api.openai.com/v1/live/$call") { headers { headers.forEach { (name, value) -> append(name, value) } } }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        refused = e
      }
    }
    throw IOException("Couldn't join the call", refused)
  }

  private fun heard(event: JsonObject, listener: Listener) {
    when (val type = event.string("type")) {
      "input_transcript.added", "output_transcript.added" -> event.child("item")?.string("text")?.let { listener.onText(type.startsWith("input"), it) }
      "turn.done" -> event.child("turn")?.let { listener.onTurn(it.string("role") == "user", it.string("transcript").orEmpty()) }
      "delegation.created" -> {
        val item = event.child("item") ?: return
        val id = item.string("id")
        if (item.string("target") != "client" || id == null) return
        listener.onRequest(id, (item["content"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.takeIf { c -> c.string("type") == "input_text" }?.string("text") }.joinToString(""))
      }
      // It hangs up itself if it can't go on.
      "error" -> Log.w("Coco", "GPT Live says ${event["error"].toString().take(500)}")
    }
  }

  private fun kotlinx.serialization.json.JsonObjectBuilder.text(text: String) = putJsonArray("content") {
    addJsonObject {
      put("type", "input_text")
      put("text", text)
    }
  }

  private companion object {
    const val MODEL = "gpt-live-1.1-codex"
    const val HANG_UP_MS = 1_000L
  }
}

internal fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.child(key: String): JsonObject? = (get(key) as JsonElement?) as? JsonObject

/** The largest text OpenAI takes in one message to a call (CONTEXT_APPEND_MAX_BYTES in Codex). */
private const val MAX_BYTES = 500

/** Cuts a text into parts OpenAI takes, never inside a character. */
internal fun split(text: String): List<String> {
  val parts = ArrayList<String>()
  val part = StringBuilder()
  var size = 0
  var at = 0
  while (at < text.length) {
    val character = text.substring(at, at + Character.charCount(text.codePointAt(at)))
    val bytes = character.encodeToByteArray().size
    if (size + bytes > MAX_BYTES) {
      parts += part.toString()
      part.clear()
      size = 0
    }
    part.append(character)
    size += bytes
    at += character.length
  }
  if (part.isNotEmpty()) parts += part.toString()
  return parts
}

package app.coco.assistant.call

import app.coco.assistant.account.CHATGPT
import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.NAME
import app.coco.assistant.account.refusal
import app.coco.assistant.account.with
import app.coco.assistant.voice.Line
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.request.headers
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/** Something the helper can do with the phone. [properties]: of its arguments, as JSON Schema; all are required but the [optional] ones. */
class Tool(val name: String, val about: String, val properties: JsonObject = JsonObject(emptyMap()), val optional: Set<String> = emptySet(), val run: suspend (JsonObject) -> String)

/** Does what GPT Live hands over: a text model on the same plan that thinks, looks things up on the web and uses the phone. */
class Helper(private val http: HttpClient, private val login: ChatGpt, private val tools: List<Tool>) {
  /** One for the whole conversation: OpenAI then has its beginning ready. */
  private val id = UUID.randomUUID().toString()

  /** Does [request], after what was said in [lines]. [say]: its sentences, as they come. */
  suspend fun help(request: String, lines: List<Line>, instructions: String, say: (String) -> Unit) {
    val input = ArrayList<JsonObject>()
    lines.takeLast(REMEMBERED).forEach { line ->
      val said = line.heard?.let { "$it—" } ?: line.said
      if (!line.stranger && said.isNotBlank()) input += message(line.mine, said)
    }
    input += message(true, request)
    repeat(MAX_STEPS) {
      val done = step(input, instructions, say)
      input += done
      val calls = done.filter { it.string("type") == "function_call" }
      if (calls.isEmpty()) return
      calls.forEach { call ->
        val outcome = run(call)
        input += buildJsonObject {
          put("type", "function_call_output")
          put("call_id", call.string("call_id"))
          put("output", outcome)
        }
      }
    }
    throw IllegalStateException("Too many steps")
  }

  private suspend fun run(call: JsonObject): String = try {
    val tool = tools.find { it.name == call.string("name") }
    tool?.run(CocoJson.parseToJsonElement(call.string("arguments").orEmpty().ifBlank { "{}" }) as JsonObject) ?: "There is no such tool"
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    "Failed: ${e.message}"
  }

  /** One answer of the model: what it says goes to [say], what it did comes back. */
  private suspend fun step(input: List<JsonObject>, instructions: String, say: (String) -> Unit): List<JsonObject> {
    val body = buildJsonObject {
      put("model", MODEL)
      put("instructions", instructions)
      put("input", JsonArray(input))
      put("tools", offered)
      put("tool_choice", "auto")
      put("parallel_tool_calls", true)
      putJsonObject("reasoning") { put("effort", "low") }
      putJsonArray("include") { add("reasoning.encrypted_content") }
      put("service_tier", "priority")
      put("prompt_cache_key", id)
      put("store", false)
      put("stream", true)
    }.toString()
    val done = login.with({ it == null }) { mine ->
      http.preparePost("$CHATGPT/responses") {
        headers {
          mine.forEach { (name, value) -> append(name, value) }
          append("originator", NAME)
          append("session-id", id)
          append("thread-id", id)
          append("Accept", "text/event-stream")
        }
        contentType(ContentType.Application.Json)
        setBody(body)
      }.execute { answer ->
        when {
          answer.status.value == 401 -> null
          !answer.status.isSuccess() -> throw refusal(answer.status.value, answer.bodyAsText())
          else -> read(answer, say)
        }
      }
    }
    return done ?: throw refusal(401, "")
  }

  private suspend fun read(answer: HttpResponse, say: (String) -> Unit): List<JsonObject> {
    val items = ArrayList<JsonObject>()
    val sentence = StringBuilder()
    val body = answer.bodyAsChannel()
    fun flush() {
      if (sentence.isNotBlank()) say(sentence.toString())
      sentence.clear()
    }
    while (true) {
      val line = body.readUTF8Line() ?: break
      if (!line.startsWith("data:")) continue
      val event = runCatching { CocoJson.parseToJsonElement(line.removePrefix("data:").trim()) as JsonObject }.getOrNull() ?: continue
      when (event.string("type")) {
        "response.output_text.delta" -> {
          sentence.append(event.string("delta"))
          if (SENTENCE_END.containsMatchIn(sentence)) flush()
        }
        "response.output_item.done" -> {
          flush()
          // Nothing is stored at OpenAI, so ids mean nothing there.
          event.child("item")?.let { items += JsonObject(it - "id") }
        }
        "response.completed" -> return items
        "response.failed", "response.incomplete", "error" -> throw IllegalStateException("The model failed: ${line.take(500)}")
      }
    }
    throw IllegalStateException("The answer ended early")
  }

  private val offered = buildJsonArray {
    addJsonObject {
      put("type", "web_search")
      put("external_web_access", true)
    }
    tools.forEach { tool ->
      addJsonObject {
        put("type", "function")
        put("name", tool.name)
        put("description", tool.about)
        put("strict", false)
        putJsonObject("parameters") {
          put("type", "object")
          put("properties", tool.properties)
          put("required", JsonArray((tool.properties.keys - tool.optional).map(::JsonPrimitive)))
        }
      }
    }
  }

  private fun message(mine: Boolean, text: String) = buildJsonObject {
    put("type", "message")
    put("role", if (mine) "user" else "assistant")
    putJsonArray("content") {
      addJsonObject {
        put("type", if (mine) "input_text" else "output_text")
        put("text", text)
      }
    }
  }

  private companion object {
    const val MODEL = "gpt-6-luna"
    const val REMEMBERED = 40
    const val MAX_STEPS = 12
    val SENTENCE_END = Regex("[.!?؟։…]\\s*$")
  }
}

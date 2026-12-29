package app.coco.assistant.account

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpHeaders
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** What Codex uses: models on a ChatGPT plan. */
const val CHATGPT = "https://chatgpt.com/backend-api/codex"

/** The plan's limit is reached, [until] then if that is known (ms). */
class LimitReached(val until: Long?) : Exception()

/** The client for everything that goes to OpenAI, which is all this app talks to. */
fun openAiClient(engine: HttpClientEngine) = HttpClient(engine) {
  expectSuccess = false
  followRedirects = false
  install(WebSockets)
  install(HttpTimeout) {
    connectTimeoutMillis = 15_000
    socketTimeoutMillis = 60_000
  }
  defaultRequest { headers.append(HttpHeaders.UserAgent, NAME) }
}

const val NAME = "coco_assistant"

/** Runs [send] with the user's login, and again with a fresh one if ChatGPT didn't take it. [refused]: whether it didn't. */
suspend fun <T> ChatGpt.with(refused: (T) -> Boolean, send: suspend (login: Map<String, String>) -> T): T {
  val login = headers()
  val answer = send(login)
  return if (refused(answer)) send(headers(refused = login.getValue("Authorization"))) else answer
}

/** Why OpenAI refused. */
fun refusal(status: Int, body: String): Exception {
  val error = runCatching { CocoJson.parseToJsonElement(body) as JsonObject }.getOrNull()?.let { it["error"] as? JsonObject ?: it }
  fun of(key: String) = error?.get(key) as? JsonPrimitive
  return when {
    "usage_limit_reached" in body -> LimitReached(of("resets_at")?.longOrNull?.times(1000))
    status == 401 -> NotConnected("ChatGPT doesn't take the sign-in. Sign in again in Coco Cloud, under AI.")
    else -> IllegalStateException("OpenAI answered $status: ${of("message")?.contentOrNull ?: of("detail")?.contentOrNull ?: body.take(200)}")
  }
}

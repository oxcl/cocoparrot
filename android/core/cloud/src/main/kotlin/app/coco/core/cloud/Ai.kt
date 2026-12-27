package app.coco.core.cloud

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.IOException
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What answers the AI features of the apps on one server (Coco AI, workers/ai). */
sealed interface AiChoice {
  data object Off : AiChoice

  /** Workers AI, on the person's Cloudflare account. */
  data object Cloudflare : AiChoice

  /** A service that speaks OpenAI's protocol: [url] is "https://openrouter.ai/api/v1". */
  data class Own(val url: String, val model: String) : AiChoice {
    val host: String get() = runCatching { URI(url).host }.getOrNull() ?: url
  }

  /** The service whose key was put on the server by hand, not by an app. */
  data object ByHand : AiChoice
}

/** What is set on the server. [choice] null: nothing has been chosen yet. [byHand]: [AiChoice.ByHand] is there to choose. */
data class AiSetting(val choice: AiChoice? = null, val byHand: Boolean = false) {
  val title: String
    get() = when (choice) {
      null, AiChoice.Off -> "Off"
      AiChoice.Cloudflare -> "Cloudflare's AI"
      is AiChoice.Own -> choice.host
      AiChoice.ByHand -> "The key on your server"
    }
}

/** Asks the service one word, so that a wrong key or model is told now and not by the first translation. */
internal suspend fun checkAi(own: AiChoice.Own, key: String, engine: HttpClientEngine) {
  val uri = runCatching { URI(own.url) }.getOrNull()
  if (uri?.scheme != "https" || uri.host == null || uri.userInfo != null) throw SetupException("The address has to start with https://, like https://openrouter.ai/api/v1.")
  // The engine is shared with everything else: only the client is closed.
  HttpClient(engine) { install(HttpTimeout) { requestTimeoutMillis = 40_000 } }.use { client ->
    val res = try {
      client.post(own.url.trimEnd('/').removeSuffix("/chat/completions") + "/chat/completions") {
        bearerAuth(key)
        contentType(ContentType.Application.Json)
        setBody(
          buildJsonObject {
            put("model", own.model)
            put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "Say hi.") }) })
          }.toString(),
        )
      }
    } catch (e: IOException) {
      throw SetupException("${own.host} doesn't answer. Check the address and your connection.")
    }
    when (res.status.value) {
      401, 403 -> throw SetupException("${own.host} doesn't accept this key.")
      402, 429 -> throw SetupException("${own.host} knows the key, but its limit is reached or there is no credit.")
      400, 404 -> throw SetupException("${own.host} doesn't know this address or model. Check how it writes the model's name.")
    }
    val choices = runCatching { (CocoJson.parseToJsonElement(res.bodyAsText()) as JsonObject)["choices"] as JsonArray }.getOrNull()
    if (!res.status.isSuccess() || choices.isNullOrEmpty()) throw SetupException("${own.host} didn't answer as an AI service does (${res.status.value}).")
  }
}

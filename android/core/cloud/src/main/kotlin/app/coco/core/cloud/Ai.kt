package app.coco.core.cloud

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the apps on one server use AI for (Coco AI, workers/ai). Each is chosen by itself. [prefix] of its settings there. */
enum class AiPart(internal val prefix: String) {
  /** A language model: translating, searching, answering. */
  Text("AI"),

  /** Speech to text. */
  Voice("VOICE"),

  /** Searching the web, and reading pages that need a browser. */
  Search("SEARCH"),

  /** Yes or no: a decision model, as for the spam filter. */
  Decide("DECIDE"),
}

/** Who does it. */
sealed interface AiChoice {
  data object Off : AiChoice

  /** Workers AI, on the person's Cloudflare account. */
  data object Cloudflare : AiChoice

  /** The language model of [AiPart.Text]. Only for deciding. */
  data object Llm : AiChoice

  /** The person's ChatGPT plan, as Codex uses it. */
  data object ChatGpt : AiChoice

  /** A service that speaks OpenAI's protocol: [url] is "https://openrouter.ai/api/v1". */
  data class Own(val url: String, val model: String) : AiChoice {
    val host: String get() = runCatching { URI(url).host }.getOrNull() ?: url
    val isOpenRouter: Boolean get() = host == "openrouter.ai"
  }

  companion object {
    const val OPENROUTER = "https://openrouter.ai/api/v1"
  }

  /** Search engines for AI, with the person's key. Only for search. */
  data object Exa : AiChoice

  data object TinyFish : AiChoice

  /** The service whose key was put on the server by hand, not by an app. Only for text. */
  data object ByHand : AiChoice

  val title: String
    get() = when (this) {
      Off -> "Off"
      Cloudflare -> "Cloudflare's AI"
      Llm -> "The AI for reading and writing"
      ChatGpt -> "ChatGPT"
      is Own -> if (isOpenRouter) "OpenRouter" else host
      Exa -> "Exa"
      TinyFish -> "TinyFish"
      ByHand -> "The key on your server"
    }

  /** Whether it is asked with a key the person puts in. */
  val hasKey: Boolean get() = this is Own || this == Exa || this == TinyFish
}

/**
 * What is set on the server. [text] null: nothing has been chosen yet. [ownVoice], [ownSearch] and [ownDecide] null: they go with [text]. [byHand]:
 * [AiChoice.ByHand] is there to choose. [chatGpt]: the person's ChatGPT is signed in there.
 */
data class AiSetting(val text: AiChoice? = null, val ownVoice: AiChoice? = null, val byHand: Boolean = false, val chatGpt: Boolean = false, val ownSearch: AiChoice? = null, val ownDecide: AiChoice? = null) {
  /** As the server sees it (workers/ai, transcribe.ts): a language model of the person's own doesn't hear. */
  val voice: AiChoice?
    get() = ownVoice ?: when (text) {
      AiChoice.ByHand -> AiChoice.Cloudflare
      is AiChoice.Own -> AiChoice.Off
      else -> text
    }

  /** As the server sees it (web.ts): of those who answer in text only ChatGPT searches. */
  val search: AiChoice?
    get() = ownSearch ?: text?.let { if (it == AiChoice.ChatGpt) it else AiChoice.Off }

  /** As the server sees it (decide.ts): Cloudflare unless there is to be no AI. */
  val decide: AiChoice?
    get() = when (ownDecide) {
      null -> text?.let { if (it == AiChoice.Off) it else AiChoice.Cloudflare }
      AiChoice.Llm -> if (text == AiChoice.Off) AiChoice.Off else AiChoice.Llm
      else -> ownDecide
    }

  operator fun get(part: AiPart) = when (part) {
    AiPart.Text -> text
    AiPart.Voice -> voice
    AiPart.Search -> search
    AiPart.Decide -> decide
  }

  fun with(part: AiPart, choice: AiChoice): AiSetting {
    val new = when (part) {
      AiPart.Text -> copy(text = choice)
      AiPart.Voice -> copy(ownVoice = choice)
      AiPart.Search -> copy(ownSearch = choice)
      AiPart.Decide -> copy(ownDecide = choice)
    }
    return new.copy(chatGpt = AiPart.entries.any { new[it] == AiChoice.ChatGpt })
  }
}

/** Asks the service one word, to hear one second of silence, to search or to decide once, so that a wrong key or model is told now and not at the first use. */
internal suspend fun checkAi(part: AiPart, choice: AiChoice, key: String, engine: HttpClientEngine) {
  val name = choice.title
  val res = when (choice) {
    is AiChoice.Own -> askOwn(part, choice, key, engine)
    AiChoice.Exa -> ask(name, engine) {
      it.post("https://api.exa.ai/search") {
        header("x-api-key", key)
        contentType(ContentType.Application.Json)
        setBody("""{"query":"hello","numResults":1}""")
      }
    }
    AiChoice.TinyFish -> ask(name, engine) { it.get("https://api.search.tinyfish.ai/") { header("X-API-Key", key); parameter("query", "hello") } }
    else -> return
  }
  when (res.status.value) {
    401, 403 -> throw SetupException(if (key.isEmpty()) "$name wants a key." else "$name doesn't accept this key.")
    402, 429 -> throw SetupException("$name knows the key, but its limit is reached or there is no credit.")
    400, 404 -> if (choice is AiChoice.Own) throw SetupException("$name doesn't know this address or model. Check how it writes the model's name.")
  }
  val answer = runCatching { CocoJson.parseToJsonElement(res.bodyAsText()) as JsonObject }.getOrNull()
  val good = when (part) {
    AiPart.Text -> !(answer?.get("choices") as? JsonArray).isNullOrEmpty()
    AiPart.Voice -> answer?.containsKey("text") == true
    AiPart.Search -> answer?.get("results") is JsonArray
    // By name (OpenRouter, TypeSafe) or in a list (OpenAI).
    AiPart.Decide -> answer?.containsKey("answers") == true
  }
  val kind = when (part) {
    AiPart.Text -> "an AI service"
    AiPart.Voice -> "a service for voice to text"
    AiPart.Search -> "a search service"
    AiPart.Decide -> "a decision model"
  }
  if (!res.status.isSuccess() || !good) throw SetupException("$name didn't answer as $kind does (${res.status.value}).")
}

// The engine is shared with everything else: only the client is closed.
private suspend fun ask(name: String, engine: HttpClientEngine, call: suspend (HttpClient) -> HttpResponse): HttpResponse =
  HttpClient(engine) { install(HttpTimeout) { requestTimeoutMillis = 40_000 } }.use { client ->
    try {
      call(client)
    } catch (e: IOException) {
      throw SetupException("$name doesn't answer. Check your connection, and the address if you put one in.")
    }
  }

private suspend fun askOwn(part: AiPart, own: AiChoice.Own, key: String, engine: HttpClientEngine): HttpResponse {
  val uri = runCatching { URI(own.url) }.getOrNull()
  if (uri?.scheme != "https" || uri.host == null || uri.userInfo != null) throw SetupException("The address has to start with https://, like https://openrouter.ai/api/v1.")
  val path = when (part) {
    AiPart.Text -> "/chat/completions"
    AiPart.Decide -> if (own.url.trimEnd('/').endsWith(SYSTEM_ONE)) SYSTEM_ONE else "/decisions"
    else -> "/audio/transcriptions"
  }
  return ask(own.host, engine) { client ->
    client.post(own.url.trimEnd('/').removeSuffix(path) + path) {
      if (key.isNotEmpty()) bearerAuth(key)
      when (part) {
        AiPart.Text -> word(own.model)
        AiPart.Decide -> question(own.model, systemOne = path == SYSTEM_ONE || own.isOpenRouter)
        else -> silence(own.model)
      }
    }
  }
}

private fun HttpRequestBuilder.word(model: String) {
  contentType(ContentType.Application.Json)
  setBody(
    buildJsonObject {
      put("model", model)
      put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "Say hi.") }) })
    }.toString(),
  )
}

/** Where TypeSafe's own service answers. */
private const val SYSTEM_ONE = "/systemone"

/** As workers/ai asks it (decide.ts): OpenAI's way, or "System One". */
private fun HttpRequestBuilder.question(model: String, systemOne: Boolean) {
  contentType(ContentType.Application.Json)
  val ask = "Is this a greeting?"
  setBody(
    buildJsonObject {
      put("model", model)
      put(if (systemOne) "state" else "input", "Hi!")
      if (systemOne) putJsonObject("questions") { putJsonObject("greeting") { put("type", "noul"); put("instructions", ask) } }
      else put("questions", buildJsonArray { add(buildJsonObject { put("type", "predicate"); put("name", "greeting"); put("instructions", ask) }) })
    }.toString(),
  )
}

private fun HttpRequestBuilder.silence(model: String) = setBody(
  MultiPartFormDataContent(
    formData {
      append("model", model)
      append("response_format", "json")
      append("file", oneSecondOfSilence(), Headers.build { append(HttpHeaders.ContentType, "audio/wav"); append(HttpHeaders.ContentDisposition, "filename=\"voice.wav\"") })
    },
  ),
)

/** WAV: 16 000 samples a second, 16 bits, one channel. */
private fun oneSecondOfSilence(): ByteArray {
  val data = 32_000
  return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
    .putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
    .put("data".toByteArray()).putInt(data).array()
}

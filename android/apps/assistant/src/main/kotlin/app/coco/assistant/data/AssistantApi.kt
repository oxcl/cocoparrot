package app.coco.assistant.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import app.coco.core.network.SkipAuth
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.readLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.OutputStream

@Serializable data class ChatGptState(val connected: Boolean)

/** Enter [userCode] at [url]; ask every [intervalSec] seconds whether that was done. */
@Serializable data class LoginCode(val userCode: String, val url: String, val intervalSec: Int)

/** What was said in one go, or written. [title]: what it was about, or its first words until that is known. */
@Serializable data class Conversation(val id: String, val title: String, val updatedAt: Long)

@Serializable data class Transcript(val messages: List<Message>, val steps: List<Step>) {
  @Serializable data class Message(val role: Role, val text: String, val at: Long)
}

/** Something Coco did: its tool [name], the [input] (JSON), and what came of it after [ms]. With a [picture] there is one of the screen after it. */
@Serializable data class Step(val id: String, val at: Long, val ms: Long?, val name: String, val input: String, val ok: Boolean, val output: String, val picture: Boolean)

/** What the user wrote in a [conversation]: a UUID, which the phone makes up for a new one. */
@Serializable data class Written(val conversation: String, val text: String, val timeZone: String, val prompt: String? = null)

/**
 * What goes with a recording: who Coco should be ([prompt]) and what the phone knows of the moment. While it is [locked], Coco can't use
 * the user's apps or earlier conversations. [away]: another app is in front. [speaking]: Coco was speaking meanwhile, which may be
 * all that was heard. [apps]: the names of those on the phone. [did]: what the phone has done at this sentence by itself.
 */
@Serializable data class Hearing(
  val conversation: String,
  val timeZone: String,
  val locked: Boolean,
  val away: Boolean,
  val speaking: Boolean,
  val prompt: String? = null,
  val languages: List<String> = emptyList(),
  val apps: List<String> = emptyList(),
  val did: List<String> = emptyList(),
)

@Serializable
enum class Role {
  @SerialName("user") User,
  @SerialName("assistant") Assistant,
}

/** What the phone can be told to do. */
@Serializable
sealed interface Action {
  @Serializable @SerialName("flashlight") data class Flashlight(val on: Boolean) : Action

  @Serializable @SerialName("toggle_flashlight") data object ToggleFlashlight : Action

  /** Ends the conversation. */
  @Serializable @SerialName("close") data object Close : Action

  @Serializable @SerialName("camera") data class Camera(val mode: Mode) : Action {
    @Serializable enum class Mode { @SerialName("photo") Photo, @SerialName("selfie") Selfie, @SerialName("video") Video }
  }

  /** [exact]: only an app with exactly this name. */
  @Serializable @SerialName("open_app") data class OpenApp(val name: String, val exact: Boolean) : Action
  @Serializable @SerialName("timer") data class Timer(val seconds: Int, val label: String) : Action
  @Serializable @SerialName("volume") data class Volume(val percent: Int) : Action

  /** The user is to unlock the phone. */
  @Serializable @SerialName("unlock") data object Unlock : Action

  /** What reads or uses the app on the screen (screen/Screen.kt). [confirm]: what the user is asked first, if not empty. */
  @Serializable sealed interface OnScreen : Action

  @Serializable @SerialName("see") data class See(val picture: Boolean) : OnScreen
  @Serializable @SerialName("tap") data class Tap(val element: Int? = null, val x: Int? = null, val y: Int? = null, val long: Boolean, val confirm: String) : OnScreen
  @Serializable @SerialName("type") data class Type(val element: Int, val text: String, val enter: Boolean, val confirm: String) : OnScreen
  @Serializable @SerialName("scroll") data class Scroll(val element: Int? = null, val direction: Direction) : OnScreen {
    @Serializable enum class Direction { @SerialName("up") Up, @SerialName("down") Down, @SerialName("left") Left, @SerialName("right") Right }
  }

  @Serializable @SerialName("key") data class Key(val key: Which) : OnScreen {
    @Serializable enum class Which { @SerialName("back") Back, @SerialName("home") Home, @SerialName("notifications") Notifications }
  }
}

@Serializable private data class Conversations(val conversations: List<Conversation>)

@Serializable private data class Done(val id: String, val ok: Boolean, val text: String, val picture: String?)

/** What the server tells about something that was said or written (docs/assistant/API.md). */
@Serializable
sealed interface CallEvent {
  /** The next piece of an answer. By voice it is a sentence, to be read aloud in its [language] (a code like "en"). */
  @Serializable @SerialName("speaking") data class Speaking(val role: Role, val text: String, val language: String? = null) : CallEvent

  /** The whole of what was said. */
  @Serializable @SerialName("said") data class Said(val role: Role, val text: String) : CallEvent

  /** It wasn't said to Coco, or it was nothing. */
  @Serializable @SerialName("ignored") data object Ignored : CallEvent

  /** The sentence isn't whole; the next one is taken for its rest. */
  @Serializable @SerialName("unfinished") data class Unfinished(val text: String) : CallEvent

  /** The phone is to do something, and say with [AssistantApi.done] what came of it. From now on it does it by itself when it hears [learn]. */
  @Serializable @SerialName("do") data class Do(val id: String, val action: Action, val learn: String? = null) : CallEvent

  /** The text model has to think about it. */
  @Serializable @SerialName("working") data object Working : CallEvent

  /** The user wants Coco to be quiet. */
  @Serializable @SerialName("stop") data object Stop : CallEvent

  @Serializable @SerialName("error") data class Failed(val reason: Reason, val until: Long? = null) : CallEvent

  @Serializable
  enum class Reason {
    /** The ChatGPT plan is used up, until [Failed.until] if that is known. */
    @SerialName("limit") Limit,
    /** ChatGPT must be connected, or connected again. */
    @SerialName("login") Login,
    /** The recording couldn't be written down. */
    @SerialName("unheard") Unheard,
    @SerialName("failed") Failed,
  }
}

/** HTTP client for the assistant Worker (docs/assistant/API.md), with the Coco Auth access token on every call. */
class AssistantApi(private val serverUrl: () -> String, private val auth: BearerTokenProvider, engine: HttpClientEngine = CocoHttp.engine()) {
  private fun base() = serverUrl().trimEnd('/') + "/api/v1/"
  private val http = CocoHttp.client(baseUrl = ::base, engine = engine, auth = auth, requestTimeoutMs = 30_000)

  suspend fun chatGpt(): ChatGptState = http.get("chatgpt").body()

  suspend fun connectChatGpt(): LoginCode = http.post("chatgpt/connect").body()

  suspend fun pollChatGpt(): ChatGptState = http.post("chatgpt/poll").body()

  suspend fun disconnectChatGpt(): ChatGptState = http.delete("chatgpt").body()

  /** The latest ones, or those before the one last said something in at [before]. */
  suspend fun conversations(before: Long? = null): List<Conversation> = http.get("conversations") { parameter("before", before) }.body<Conversations>().conversations

  suspend fun conversation(id: String): Transcript = http.get("conversations/$id").body()

  /** All of it as one page, pictures included. */
  suspend fun report(id: String): ByteArray = http.get("conversations/$id/report").body()

  /** The screen after a step, a JPEG. */
  suspend fun picture(step: String): ByteArray = http.get("steps/$step/picture").body()

  /** Keeps the screen after the [CallEvent.Do] with this id. No model sees it. */
  suspend fun addPicture(step: String, jpeg: ByteArray) {
    http.put("steps/$step/picture") {
      contentType(ContentType.Image.JPEG)
      setBody(jpeg)
    }
  }

  suspend fun deleteConversation(id: String) {
    http.delete("conversations/$id")
  }

  /** Sends what the user wrote and hands [onEvent] the answer as it comes. Cancel to stop it. */
  suspend fun chat(written: Written, onEvent: suspend (CallEvent) -> Unit) = stream("chat", written, onEvent)

  /** Opens the connection to the server and renews the access token if it is old, so that [hear] needn't wait for either. */
  suspend fun warmUp() = coroutineScope {
    launch { quietly { http.get("/health") { attributes.put(SkipAuth, true) } } }
    launch { quietly { auth.accessToken() } }
    Unit
  }

  /** Sends a [recording] (WAV) and hands [onEvent] what it leads to. Cancel to stop that. */
  suspend fun hear(recording: ByteArray, about: Hearing, onEvent: suspend (CallEvent) -> Unit) = stream(
    "hear",
    MultiPartFormDataContent(
      formData {
        append("request", CocoJson.encodeToString(Hearing.serializer(), about))
        append("file", recording, Headers.build {
          append(HttpHeaders.ContentType, "audio/wav")
          append(HttpHeaders.ContentDisposition, "filename=\"audio.wav\"")
        })
      },
    ),
    onEvent,
  )

  private suspend inline fun <reified T> stream(path: String, body: T, noinline onEvent: suspend (CallEvent) -> Unit) {
    val request = http.preparePost(path) {
      setBody(body)
      timeout {
        requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        socketTimeoutMillis = 25_000 // the server sends an empty line every 10 s
      }
    }
    request.execute { it.events(onEvent) }
  }

  /** Says what came of a [CallEvent.Do]. [picture]: of the screen, a JPEG in base64. */
  suspend fun done(id: String, ok: Boolean, text: String, picture: String? = null) {
    http.post("done") { setBody(Done(id, ok, text, picture)) }
  }

  /** Writes a model for recognising commands to [to]. */
  suspend fun speechModel(file: String, to: OutputStream) = http.prepareGet("speech/$file") {
    timeout {
      requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
      socketTimeoutMillis = 30_000
    }
  }.execute { it.bodyAsChannel().toInputStream().copyTo(to) }.let {}

  private suspend fun HttpResponse.events(onEvent: suspend (CallEvent) -> Unit) {
    val lines = bodyAsChannel()
    while (true) {
      val line = lines.readLine() ?: break
      if (line.isNotBlank()) onEvent(CocoJson.decodeFromString(CallEvent.serializer(), line))
    }
  }

  /** What fails here fails again, and is told, with the first sentence. */
  private suspend fun quietly(block: suspend () -> Unit) = try {
    block()
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
  }
}

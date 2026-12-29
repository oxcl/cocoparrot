package app.coco.messenger.cloud

import app.coco.core.ai.TranslateClient
import app.coco.core.ai.TranslationMemory
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.LiveUpdates
import app.coco.core.network.pathSegment
import app.coco.core.push.PushRegistration
import app.coco.core.search.AgentSearchClient
import app.coco.core.search.SearchClient
import app.coco.core.settings.SavedSetting
import app.coco.core.settings.SettingsBody
import app.coco.core.voice.VoiceClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/**
 * HTTP client for the messenger Worker: phone endpoints (`/api/device/…`) and the v1 API (docs/messenger/API.md). Every call
 * carries the Coco Auth access token from [auth] (refreshed automatically); errors are core:network ApiExceptions.
 * [serverUrl] is read per request, so changing it in settings needs no new client.
 */
class CloudApi(
  private val serverUrl: () -> String,
  auth: BearerTokenProvider?,
  translations: TranslationMemory = TranslationMemory(),
  engine: HttpClientEngine = OkHttp.create(),
) : AutoCloseable {
  constructor(serverUrl: String, auth: BearerTokenProvider?, engine: HttpClientEngine = OkHttp.create()) :
    this({ serverUrl }, auth, engine = engine)

  private val http = CocoHttp.client(
    baseUrl = { serverUrl().trimEnd('/') + "/api/" },
    engine = engine,
    auth = auth,
    websockets = true,
    requestTimeoutMs = 30_000,
  )

  private fun conv(lineId: Int, key: String) = "v1/conversations/$lineId/${pathSegment(key)}"

  // ---------- Phone endpoints ----------

  /** Registers this phone for the signed-in session; the same [installationId] always means the same device. */
  suspend fun register(name: String, installationId: String, push: PushRegistration?): RegisterResponse =
    http.post("device/register") { setBody(RegisterRequest(name, installationId, push)) }.body()

  suspend fun registerLines(lines: List<SimLine>): List<OwnLine> =
    http.post("device/lines") { setBody(LinesRequest(lines)) }.body<OwnLinesResponse>().lines

  suspend fun uploadMessages(messages: List<UploadMessage>) {
    http.post("device/messages") { setBody(UploadRequest(messages)) }
  }

  /** The files of this phone's MMS that the server doesn't have, newest first. */
  suspend fun wantedFiles(): List<WantedFile> = http.get("device/attachments").body<WantedFiles>().wanted

  suspend fun bringFile(id: String, file: ByteArray) {
    http.put("device/attachments/${pathSegment(id)}") { file(file) }
  }

  /** The phone doesn't have it (any more), or it is too large. */
  suspend fun cantBring(id: String) {
    http.delete("device/attachments/${pathSegment(id)}")
  }

  /** A picture of an [OutboxItem]. */
  suspend fun fileToSend(id: String): ByteArray = http.get("device/attachments/${pathSegment(id)}") { slow() }.body()

  /** How the server reaches this phone from now on; "409 push_unsupported" if it can't deliver that. Answers what it can. */
  suspend fun setPush(push: PushRegistration): List<String> =
    http.put("device/push") { setBody(push) }.body<PushResponse>().pushTransports

  suspend fun claimOutbox(): List<OutboxItem> = http.get("device/outbox").body<OutboxResponse>().items

  suspend fun reportOutbox(id: String, sent: Boolean, error: String?) {
    http.post("device/outbox/${pathSegment(id)}") { setBody(OutboxReport(if (sent) "sent" else "failed", error)) }
  }

  /** Tells the server what was set here ([changed]); answers everything the person set, on any phone. */
  suspend fun saveSettings(changed: List<SavedSetting>): List<SavedSetting> =
    http.put("device/settings") { setBody(SettingsBody(changed)) }.body<SettingsBody>().settings

  suspend fun saveBackground(id: String, picture: ByteArray) {
    http.put("device/backgrounds/${pathSegment(id)}") { file(picture) }
  }

  suspend fun background(id: String): ByteArray = http.get("device/backgrounds/${pathSegment(id)}") { slow() }.body()

  suspend fun reportCrash(report: String) {
    http.post("device/crash") { setBody(CrashReport(report)) }
  }

  // ---------- v1 ----------

  /** What this user changes anywhere, as it happens (docs/SHARED.md §13). */
  fun live(onConnected: () -> Unit) = LiveUpdates(http, { serverUrl().trimEnd('/') + "/api/v1/live" }) { if (it) onConnected() }

  suspend fun me(): MeResponse = http.get("v1/me").body()

  suspend fun views(): ViewsResponse = http.get("v1/views").body()

  /** Message search across every line this user can read: the shared contract (core:search), `tier=index`. */
  val search = SearchClient(http, "v1/search")

  /** Agentic search (core:search): `POST /api/v1/search/agent`, answered as a stream. */
  val agent = AgentSearchClient(http, "v1/search/agent")

  /** Translation of messages (the shared core:ai client; this phone keeps the answers). */
  val translate = TranslateClient(http, "v1/translate", translations)

  /** Voice to text (the shared core:voice client). */
  val voice = VoiceClient(http, "v1/transcribe")

  suspend fun lines(): List<Line> = http.get("v1/lines").body<LinesResponse>().lines

  suspend fun conversations(view: String, before: Long? = null, limit: Int = 50): ConversationList =
    http.get("v1/conversations") {
      parameter("view", view)
      before?.let { parameter("before", it) }
      parameter("limit", limit)
    }.body()

  suspend fun thread(lineId: Int, key: String, trash: Boolean = false): ThreadResponse =
    http.get(conv(lineId, key)) { if (trash) parameter("view", "trash") }.body()

  suspend fun setState(lineId: Int, key: String, state: StateRequest) {
    http.post("${conv(lineId, key)}/state") { setBody(state) }
  }

  /** With the messages up to [until]; later ones aren't touched. */
  suspend fun setSpam(lineId: Int, key: String, spam: Boolean, until: Long) {
    http.post("${conv(lineId, key)}/spam") { setBody(SpamRequest(spam, until)) }
  }

  /** Whether a text that just arrived [from] somebody is spam, as far as the server's AI can tell. */
  suspend fun isSpam(from: String, text: String): Boolean =
    http.post("v1/spam") { setBody(SpamQuestion(from, text)) }.body<SpamAnswer>().spam

  suspend fun setTrashed(lineId: Int, key: String, trashed: Boolean, until: Long) {
    http.post("${conv(lineId, key)}/trash") { setBody(TrashRequest(trashed, until)) }
  }

  suspend fun messageAction(ids: List<String>, action: String) {
    http.post("v1/messages/action") { setBody(MessageActionRequest(ids, action)) }
  }

  /** A picture or another file of a message. */
  suspend fun file(id: String): ByteArray = http.get("v1/attachments/${pathSegment(id)}") { slow() }.body()

  /** A picture for the next [send]; answers its id. */
  suspend fun uploadPicture(picture: ByteArray): String = http.post("v1/attachments") { file(picture) }.body<UploadedPicture>().id

  /** Safe to retry with the same [clientId]: the server queues it once. [pictures] are ids of [uploadPicture]. */
  suspend fun send(lineId: Int, to: String, body: String, clientId: String? = null, pictures: List<String> = emptyList()): SendResponse =
    http.post("v1/send") { setBody(SendRequest(lineId, to, body, clientId, pictures)) }.body()

  /** An empty [body] deletes the draft. */
  suspend fun saveDraft(lineId: Int?, to: String, body: String) {
    http.put("v1/drafts") { setBody(DraftRequest(lineId, to, body)) }
  }

  /** Removes a phone (this one, on sign-out): its lines go offline and anything waiting to be sent from them fails. */
  suspend fun removeDevice(id: String) {
    http.delete("v1/devices/${pathSegment(id)}")
  }

  suspend fun changes(since: Long): ChangesResponse = http.get("v1/changes") { parameter("since", since) }.body()

  private fun HttpRequestBuilder.file(file: ByteArray) {
    contentType(ContentType.Application.OctetStream)
    setBody(file)
    slow()
  }

  /** Files take longer than what the others ask for. */
  private fun HttpRequestBuilder.slow() = timeout {
    requestTimeoutMillis = 180_000
    socketTimeoutMillis = 60_000
  }

  override fun close() = http.close()
}

package app.coco.dialer.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.voice.VoiceClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable

/** A contact as the server tells of it; of a [deleted] one only that. */
@Serializable
data class ServerContact(
  val id: String,
  val rev: Long,
  val deleted: Boolean = false,
  val name: String = "",
  val company: String = "",
  val notes: String = "",
  val starred: Boolean = false,
  val phones: List<Entry> = emptyList(),
  val emails: List<Entry> = emptyList(),
) {
  val card: Card get() = Card(name, company, notes, starred, phones, emails)
}

@Serializable data class ChangesPage(val changes: List<ServerContact>, val rev: Long, val more: Boolean)

/** A change made here from the version [base] (0: a new contact). No defaults: everything is sent. */
@Serializable
data class Upload(
  val id: String,
  val base: Long,
  val deleted: Boolean,
  val name: String,
  val company: String,
  val notes: String,
  val starred: Boolean,
  val phones: List<Entry>,
  val emails: List<Entry>,
) {
  /** [card] null deletes it. */
  constructor(id: String, base: Long, card: Card?) :
    this(id, base, card == null, card?.name.orEmpty(), card?.company.orEmpty(), card?.notes.orEmpty(), card?.starred == true, card?.phones.orEmpty(), card?.emails.orEmpty())
}

@Serializable data class Uploads(val changes: List<Upload>)
@Serializable data class Saved(val id: String, val rev: Long)
@Serializable data class UploadResult(val saved: List<Saved>, val stale: List<String>)

/** The server's side of the sync. */
interface ContactServer {
  suspend fun changes(since: Long): ChangesPage
  suspend fun upload(changes: List<Upload>): UploadResult
}

/** HTTP client for the dialer Worker (docs/dialer/API.md). Every call carries the Coco Auth access token from [auth]. */
class DialerApi(serverUrl: () -> String, auth: BearerTokenProvider?, engine: HttpClientEngine = CocoHttp.engine()) : ContactServer {
  private val http = CocoHttp.client(baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" }, engine = engine, auth = auth, requestTimeoutMs = 30_000)

  /** Voice to text (the shared core:voice client). */
  val voice = VoiceClient(http, "transcribe")

  override suspend fun changes(since: Long): ChangesPage = http.get("changes") { parameter("since", since) }.body()

  override suspend fun upload(changes: List<Upload>): UploadResult = http.post("changes") { setBody(Uploads(changes)) }.body()
}

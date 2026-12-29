package app.coco.mail

import app.coco.core.ai.TranslateClient
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import app.coco.core.network.pathSegment
import app.coco.core.push.PushRegistration
import app.coco.core.search.AgentSearchClient
import app.coco.core.search.SearchClient
import app.coco.core.settings.SavedSetting
import app.coco.core.settings.SettingsBody
import app.coco.core.voice.VoiceClient
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * The mail backend (`/api/…`, `/ws`) over the shared Coco HTTP client: every call carries the Coco Auth access token
 * from [auth] (refreshed automatically) and errors are core:network ApiExceptions. [serverUrl] is read per request.
 */
class MailApi(
  val serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = CocoHttp.engine(),
) {
  constructor(serverUrl: String, auth: BearerTokenProvider?, engine: HttpClientEngine = CocoHttp.engine()) : this({ serverUrl }, auth, engine)

  val http: HttpClient = CocoHttp.client(serverUrl, engine, auth, websockets = true)

  private fun HttpRequestBuilder.query(vararg pairs: Pair<String, Any?>) = pairs.forEach { (k, v) -> if (v != null) parameter(k, v) }

  suspend fun me(): Me = http.get("api/me").body()

  // ---- reading ----
  suspend fun accounts(): List<Account> = http.get("api/accounts").body()
  suspend fun views(): ViewsResponse = http.get("api/views").body()

  suspend fun inbox(view: String, before: Long? = null, limit: Int = 30): InboxPage =
    http.get("api/inbox") { query("view" to view, "before" to before, "limit" to limit) }.body()

  /** The shared search contract (core:search): `GET /api/search?q&tier=index|upstream…`, every account at once. */
  val search = SearchClient(http, "api/search")

  /** Agentic search (core:search): `POST /api/search/agent`, answered as a stream. */
  val agent = AgentSearchClient(http, "api/search/agent")

  /** Translation of mail (the shared core:ai client; the server caches every answer). */
  val translate = TranslateClient(http, "api/translate")

  /** Voice to text (the shared core:voice client). */
  val voice = VoiceClient(http, "api/transcribe")

  /** One account, one folder (limit ≤ 30). Items from this endpoint lack the account fields, so fill them in. */
  suspend fun accountMessages(account: Int, label: String, email: String, before: Long? = null, limit: Int = 30): InboxPage {
    val page: InboxPage = http.get("api/messages") { query("account" to account, "label" to label, "before" to before, "limit" to limit) }.body()
    return page.copy(items = page.items.map { it.copy(account_id = account, account_email = email) })
  }

  suspend fun folders(account: Int): List<Folder> = http.get("api/accounts/$account/folders").body<FolderList>().folders

  /** Live provider folder listing; [cursor] is the opaque `next` from the previous page. */
  suspend fun folderMessages(account: Int, folderId: String, email: String, cursor: String? = null, limit: Int = 30): InboxPage {
    val page: InboxPage = http.get("api/accounts/$account/folders/${pathSegment(folderId)}/messages") { query("limit" to limit, "cursor" to cursor) }.body()
    return page.copy(items = page.items.map { it.copy(account_id = account, account_email = email) })
  }

  suspend fun message(account: Int, id: String): FullMessage = http.get("api/messages/$account/${pathSegment(id)}").body()

  suspend fun attachment(account: Int, id: String, attId: String): ByteArray =
    http.get("api/messages/$account/${pathSegment(id)}/attachments/${pathSegment(attId)}").readRawBytes()

  /** The conversation a message is in, oldest first, itself included. */
  suspend fun thread(account: Int, id: String): List<MailItem> = http.get("api/messages/$account/${pathSegment(id)}/thread").body<InboxPage>().items

  /** Everyone mail was exchanged with, the likeliest first. */
  suspend fun contacts(): People = http.get("api/contacts").body()

  // ---- writing: drafts, which the server sends (docs/mail/API.md §5) ----
  suspend fun drafts(): List<Draft> = http.get("api/drafts").body<DraftList>().items

  /** Saves what [draft] says over revision [rev]; 409 when it was changed, sent or discarded elsewhere since. */
  suspend fun saveDraft(id: String, draft: Draft, rev: Int, copyOf: String?): Int = http.put("api/drafts/$id") {
    setBody(JsonObject(CocoJson.encodeToJsonElement(Draft.serializer(), draft).jsonObject + mapOf("rev" to JsonPrimitive(rev), "copyOf" to JsonPrimitive(copyOf))))
  }.body<Saved>().rev

  suspend fun uploadDraftFile(id: String, file: String, content: File) {
    http.put("api/drafts/$id/files/$file") {
      timeout { requestTimeoutMillis = 600_000 }
      contentType(ContentType.Application.OctetStream)
      setBody(content.readBytes())
    }
  }

  suspend fun draftFile(id: String, file: String): ByteArray = http.get("api/drafts/$id/files/$file").readRawBytes()

  suspend fun deleteDraft(id: String) { http.delete("api/drafts/$id") }

  /** The server sends it in a few seconds; until then [cancelDraft] takes it back. */
  suspend fun sendDraft(id: String) { http.post("api/drafts/$id/send") { setBody(JsonObject(emptyMap())) } }
  suspend fun cancelDraft(id: String): Draft = http.post("api/drafts/$id/cancel") { setBody(JsonObject(emptyMap())) }.body()

  // ---- changing ----
  suspend fun setSeen(account: Int, id: String, seen: Boolean) {
    http.post("api/messages/$account/${pathSegment(id)}/seen") { setBody(buildJsonObject { put("seen", seen) }) }
  }

  /** What a mail is moved by: labels put on it and taken off. How it gets back to where it was, null when it can't. */
  suspend fun modify(account: Int, id: String, add: List<String> = emptyList(), remove: List<String> = emptyList()): Undo? =
    http.post("api/messages/$account/${pathSegment(id)}/modify") {
      setBody(JsonObject(mapOf("add" to JsonArray(add.map(::JsonPrimitive)), "remove" to JsonArray(remove.map(::JsonPrimitive)))))
    }.body<Modified>().undo

  /** Leaves the mailing list a message is from. */
  suspend fun unsubscribe(account: Int, id: String): Unsubscribed =
    http.post("api/messages/$account/${pathSegment(id)}/unsubscribe") { setBody(JsonObject(emptyMap())) }.body()

  /** Answers the invitation in a message ("accepted", "tentative", "declined"); how it stands after that. */
  suspend fun respondInvite(account: Int, id: String, response: String): Invite =
    http.post("api/messages/$account/${pathSegment(id)}/invite/respond") { setBody(buildJsonObject { put("response", response) }) }.body()

  /** Puts the events of a message's calendar file into Coco Calendar (a cancellation removes them). */
  suspend fun importInvite(account: Int, id: String): Invite =
    http.post("api/messages/$account/${pathSegment(id)}/invite/import") { setBody(JsonObject(emptyMap())) }.body()

  suspend fun sync(account: Int) { http.post("api/accounts/$account/sync") { setBody(JsonObject(emptyMap())) } }
  suspend fun protonLogin(req: ProtonLoginRequest): ConnectResult = http.post("api/proton/login") { setBody(req) }.body()
  suspend fun imapConnect(req: ImapRequest): ConnectResult = http.post("api/imap/connect") { setBody(req) }.body()

  /** Ask the server for a one-time browser link that connects a Google/Microsoft account for this login. */
  suspend fun connectStart(provider: String, lite: Boolean = false, hint: String? = null): String =
    http.post("api/connect/start") { setBody(ConnectStartRequest(provider, lite, hint)) }.body<ConnectStartResponse>().url

  /** Tells the server what was set here; answers all of the person's settings. */
  suspend fun saveSettings(changed: List<SavedSetting>): List<SavedSetting> =
    http.put("api/device/settings") { setBody(SettingsBody(changed)) }.body<SettingsBody>().settings

  /**
   * How the server reaches this phone (this sign-in of the app) from now on; "409 push_unsupported" if it can't deliver
   * that, and nothing changes. "none" is also how the phone lets go before signing out. Answers what the server can.
   */
  suspend fun setPush(push: PushRegistration): List<String> =
    http.put("api/device/push") { setBody(push) }.body<PushResponse>().pushTransports

  /** For a phone that checks by itself: what arrived since [since] (the `now` of the last answer; none the first time). */
  suspend fun newMail(since: Long?): NewMail = http.get("api/device/new") { query("since" to since) }.body()

  // ---- own domains & aliases ----
  suspend fun aliases(account: Int): AliasList = http.get("api/accounts/$account/aliases").body()

  suspend fun createAlias(account: Int, local: String, tier: String?, note: String?) {
    http.post("api/accounts/$account/aliases") {
      setBody(buildJsonObject { put("local", local); if (tier != null) put("tier", tier); if (!note.isNullOrBlank()) put("note", note) })
    }
  }

  /** Only the given fields change. [tier] = "" means "back to the domain's tier" (sent as JSON null). */
  suspend fun patchAlias(account: Int, address: String, enabled: Boolean? = null, tier: String? = null, note: String? = null) {
    http.patch("api/accounts/$account/aliases/${pathSegment(address)}") {
      setBody(
        buildJsonObject {
          if (enabled != null) put("enabled", enabled)
          if (tier != null) { if (tier.isEmpty()) put("tier", JsonNull) else put("tier", tier) }
          if (note != null) put("note", note)
        },
      )
    }
  }

  suspend fun addDomain(domain: String, catchAll: Boolean, tier: String?): ConnectResult? = runCatching {
    http.post("api/domains") { setBody(buildJsonObject { put("domain", domain); put("catchAll", catchAll); if (tier != null) put("tier", tier) }) }
      .body<ConnectResult>()
  }.getOrNull()

  suspend fun removeAccount(id: Int) { http.delete("api/accounts/$id") }

  /** Sends at once: an answer typed into a notification. */
  suspend fun send(req: SendRequest) { http.post("api/send") { setBody(req) } }
}

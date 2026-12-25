package app.coco.mail

import app.coco.core.model.LenientBool
import app.coco.core.model.SidebarGroup
import app.coco.core.model.SidebarResponse
import app.coco.core.model.SidebarTier
import app.coco.core.model.SidebarView
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class Account(
    val id: Int,
    val email: String,
    val status: String = "ok",
    val provider: String = "",
    val tier: String? = null,
)

@Serializable
data class MailItem(
    val account_id: Int = 0,
    val account_email: String = "",
    val id: String,
    val thread_id: String? = null,
    val internal_date: Long = 0,
    val subject: String? = null,
    val from_addr: String? = null,
    val to_addr: String? = null,
    val snippet: String? = null,
    val unread: Int = 0,
    val tier: String? = null,
    val labels: List<String> = emptyList(),
)

@Serializable
data class InboxPage(val items: List<MailItem> = emptyList(), val hasMore: Boolean = false, val next: String? = null)

/** A provider-native folder / label / category from GET /api/accounts/:id/folders. */
@Serializable
data class Folder(
    val id: String,
    val name: String,
    val kind: String = "folder", // system | category | label | folder
    val parentId: String? = null,
    val label: String? = null,   // set when it is one of our normalised labels (INBOX SENT …): use the fast local list
    val unread: Int? = null,
    val total: Int? = null,
) {
    val title get() = name.substringAfterLast('/')
    val depth get() = name.count { it == '/' }
}

@Serializable
data class FolderList(val folders: List<Folder> = emptyList())

@Serializable
data class Attachment(
    val filename: String = "attachment",
    val mimeType: String = "application/octet-stream",
    val size: Long = 0,
    val attachmentId: String,
)

@Serializable
data class FullMessage(
    val id: String = "",
    val threadId: String? = null,
    val labels: List<String> = emptyList(),
    val subject: String? = null,
    val from: String? = null,
    val to: String? = null,
    val cc: String? = null,
    val date: String? = null,
    val messageId: String? = null,
    val text: String? = null,
    val html: String? = null,
    val attachments: List<Attachment> = emptyList(),
    val invite: Invite? = null,
    val alias: ReceivedAt? = null,
    val references: String? = null,
    val reply: ReplyAddresses = ReplyAddresses(),
    /** Set on a mailing list's mail that says how to leave it. */
    val unsubscribe: JsonObject? = null,
) {
    val unread get() = "UNREAD" in labels
    val starred get() = "STARRED" in labels
}

/** Who an answer goes to: the sender, or where they asked for answers; [all] when there is anyone else. */
@Serializable
data class ReplyAddresses(val to: String = "", val all: Everyone? = null)

@Serializable
data class Everyone(val to: String, val cc: String = "")

/** How a moved message gets back: labels to put on the message [id] (it may have a new one) and to take off. */
@Serializable
data class Undo(val id: String, val add: List<String> = emptyList(), val remove: List<String> = emptyList())

@Serializable
data class Modified(val undo: Undo? = null)

/** How leaving a mailing list went: [method] "manual" leaves it to the person, on the page at [url]. */
@Serializable
data class Unsubscribed(val method: String = "", val url: String? = null, val disabledAlias: String? = null)

/** The address on an own domain a mail came to. */
@Serializable
data class ReceivedAt(val address: String)

@Serializable
data class Me(
    val kind: String = "",
    val name: String = "",
    val scopes: List<String> = emptyList(),
    val perspective: String = "",
)

/** [from] is the address to send as, on an own domain ([account]); every other account has only its own. */
@Serializable
data class SendRequest(
    val account: Int,
    val to: String,
    val cc: String = "",
    val bcc: String = "",
    val subject: String,
    val text: String,
    val inReplyTo: String? = null,
    val threadId: String? = null,
    val from: String? = null,
    val references: String? = null,
)

/** Result of /api/proton/login and /api/imap/connect: status is ok | error | captcha | 2fa. */
@Serializable
data class ConnectResult(
    val status: String,
    val id: String? = null,
    val url: String? = null,
    val message: String? = null,
    val accountId: Int? = null,
)

@Serializable
data class ProtonLoginRequest(val email: String? = null, val password: String? = null, val id: String? = null, val code: String? = null)

@Serializable
data class ImapRequest(
    val email: String,
    val password: String,
    val host: String? = null,
    val port: Int? = null,
    val username: String? = null,
    val smtpHost: String? = null,
    val smtpPort: Int? = null,
    val security: String? = null,
    val smtpSecurity: String? = null,
)

@Serializable
data class ConnectStartRequest(val provider: String, val lite: Boolean = false, val hint: String? = null)

@Serializable
data class ConnectStartResponse(val url: String, val expiresInSec: Int = 300)

/** What the server can deliver, as PUT /api/device/push answers. */
@Serializable
data class PushResponse(val pushTransports: List<String> = emptyList())

/**
 * GET /api/device/new: the mail that arrived since the last check, each as the string map a push carries, and the
 * server's time to ask from next.
 */
@Serializable
data class NewMail(val now: Long, val items: List<Map<String, String>> = emptyList())

/** The backend finishes browser sign-in by redirecting to cocomail://connected?status=ok&email=… (or status=error&message=…). */
data class ConnectLink(val ok: Boolean, val email: String?, val message: String?)

fun parseConnectLink(link: String?): ConnectLink? {
    val u = runCatching { java.net.URI(link ?: return null) }.getOrNull() ?: return null
    if (u.scheme != "cocomail" || u.host != "connected") return null
    val q = (u.rawQuery ?: "").split('&').filter { it.contains('=') }.associate {
        val (k, v) = it.split('=', limit = 2)
        k to java.net.URLDecoder.decode(v, "UTF-8")
    }
    return ConnectLink(q["status"] == "ok", q["email"], q["message"])
}

/** What the user is looking at in the list: "all", "unread", a tier, or a folder label. */
data class View(val key: String, val title: String, val account: Int? = null, val folderId: String? = null)

/** The drawer: the shared Coco sidebar (core:model). Mail views are mapped to icons by id; tier views carry `tier`. */
typealias ViewsResponse = SidebarResponse
typealias ViewGroup = SidebarGroup
typealias ViewItem = SidebarView
typealias TierDef = SidebarTier

/** Only used until /api/views has loaded (or if it fails). The server is the source of truth. */
val FALLBACK_SIDEBAR = SidebarResponse(listOf(SidebarGroup("attention", "", listOf(SidebarView("inbox", "Inbox"), SidebarView("all", "All mail")))))

val DEFAULT_VIEW = View("inbox", "Inbox")
val ALL_VIEW = View("all", "All mail")

/** Messages pushed over /ws. */
sealed interface LiveEvent {
    data class Mailbox(val accountId: Int) : LiveEvent
    data object Accounts : LiveEvent
    data object Drafts : LiveEvent
}

/**
 * Proton signs mail to non-Proton recipients as a PGP "clear-signed" message: readable text wrapped in
 * `-----BEGIN PGP SIGNED MESSAGE-----` / `Hash:` header and a `-----BEGIN PGP SIGNATURE-----` block.
 * Show just the text. Works on bodies and on one-line snippets. (Real PGP-encrypted mail can't be read here.)
 */
fun stripPgpSigned(t: String): String {
    if (!t.contains("BEGIN PGP SIGNED MESSAGE")) return t
    return t.replace(Regex("-----BEGIN PGP SIGNED MESSAGE-----\\s*(Hash:\\s*[A-Za-z0-9]+\\s*)*"), "")
        .replace(Regex("-----BEGIN PGP SIGNATURE-----[\\s\\S]*$"), "")
        .replace(Regex("(?m)^- (-)"), "$1") // undo dash-escaping of lines that start with '-'
        .trim()
}

fun isPgpSigned(t: String?) = t?.contains("BEGIN PGP SIGNED MESSAGE") == true

/** One address on an owned domain (GET /api/accounts/:id/aliases). `tier` null = the domain's own tier. */
@Serializable
data class Alias(
    val address: String,
    @Serializable(with = LenientBool::class) val enabled: Boolean = true,
    val tier: String? = null,
    val note: String? = null,
    val count: Int = 0,
    val last_at: Long? = null,
    val unread: Int? = null,
)

@Serializable
data class AliasList(
    val domain: String = "",
    @Serializable(with = LenientBool::class) val catchAll: Boolean = false,
    val aliases: List<Alias> = emptyList(),
)

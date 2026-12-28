package app.coco.messenger.cloud

import app.coco.messenger.data.Attachment
import app.coco.messenger.data.Fetch
import app.coco.messenger.data.mmsSummary
import app.coco.core.model.SidebarLine
import app.coco.core.model.SidebarResponse
import app.coco.core.push.PushRegistration
import kotlinx.serialization.Serializable

/**
 * Same normalization as the backend (workers/messenger/src/lib.ts addressKey), so "+1 (555) 123-4567"
 * and "5551234567" are the same conversation.
 */
fun addressKey(address: String): String =
  groupOf(address)?.map(::oneKey)?.distinct()?.sorted()?.joinToString(",") ?: oneKey(address)

/** The people of a group conversation, whose address is theirs with commas between; null for one person or a sender name. */
fun groupOf(address: String): List<String>? =
  if (',' !in address) null else address.split(',').map { it.trim() }.takeIf { people -> people.all { canReceive(it) || MAIL.matches(it) } }

private val MAIL = Regex("\\S+@\\S+")

private fun oneKey(address: String): String {
  // Same characters as JavaScript's \s (which includes Unicode spaces such as NBSP) plus - ( ) .
  val compact = address.replace(Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF\\-().]"), "")
  if (Regex("^\\+?\\d+$").matches(compact)) {
    val digits = compact.filter { it.isDigit() }
    return if (digits.length > 10) digits.takeLast(10) else digits
  }
  return compact.lowercase()
}

/** Whether [address] can be answered: a number or a group, not a sender name such as "Google". */
fun canAnswer(address: String): Boolean = canReceive(address) || groupOf(address) != null

/** Whether SMS can go to [address]: a number, not a sender name such as "Google", nor a group (that takes MMS). */
fun canReceive(address: String): Boolean = address.any { it.isDigit() } && address.none { it.isLetter() || it == ',' }

fun conversationId(lineId: Int, addressKey: String) = "$lineId:$addressKey"

/**
 * What a chat shows of texts that failed: not those that were sent again, since the later one (by [date], with the same
 * [body]) says how it went. An MMS is sent again in its own place, and two with the same words can have other pictures.
 */
private fun <T> resent(sent: List<T>, body: (T) -> String, date: (T) -> Long): (String, Long) -> Boolean {
  val latest = HashMap<String, Long>()
  sent.forEach { latest.merge(body(it).trim(), date(it), ::maxOf) }
  return { text, at -> (latest[text.trim()] ?: at) > at }
}

fun withoutResent(t: ThreadResponse): ThreadResponse {
  val sent = t.messages.filter { it.fromMe && !it.isMms }.map { it.body to it.date } + t.pending.map { it.body to it.createdAt }
  val again = resent(sent, { it.first }, { it.second })
  // One that went to the server first is on its phone too, with what became of it (whose dates are whole seconds).
  val mms = t.messages.filter { it.fromMe && it.isMms }
  return t.copy(
    messages = t.messages.filterNot { it.fromMe && !it.isMms && it.status == "failed" && again(it.body, it.date) },
    pending = t.pending.filterNot { p ->
      p.status == "failed" && (again(p.body, p.createdAt) || mms.any { it.body == mmsSummary(p.attachments, p.body) && it.date + 1000 > p.createdAt })
    },
  )
}

// ---------- /api/device (phone-only) ----------

/**
 * Sent with the Coco Auth access token right after signing in: makes this phone a device of the signed-in user. Without
 * [push] the server keeps how it reached this phone before.
 */
@Serializable data class RegisterRequest(val name: String, val installationId: String, val push: PushRegistration? = null)

@Serializable data class UserRef(val id: Long, val username: String, val kind: String)

@Serializable data class RegisterResponse(val deviceId: String, val user: UserRef? = null, val pushTransports: List<String>)

@Serializable
data class UploadMessage(
  val localId: Long,
  val threadId: Long?,
  val subId: Int?,
  val address: String,
  val sender: String?,
  val body: String,
  val type: Int,
  val date: Long,
  val read: Boolean,
  val attachments: List<UploadAttachment> = emptyList(),
  /** In Spam since it arrived ([app.coco.messenger.sms.SpamFilter]). */
  val spam: Boolean = false,
)

/** A file of an MMS. The server asks for the file itself later ([WantedFile]). */
@Serializable data class UploadAttachment(val type: String, val name: String? = null)

/** The [n]th file of an MMS of this phone, which the server doesn't have yet. */
@Serializable data class WantedFile(val id: String, val localId: Long, val n: Int)

@Serializable data class WantedFiles(val wanted: List<WantedFile>)

@Serializable data class UploadRequest(val messages: List<UploadMessage>)

/** The ids of the push transports this server can deliver. */
@Serializable data class PushResponse(val pushTransports: List<String>)

@Serializable
data class OutboxItem(
  val id: String,
  val address: String,
  val body: String,
  val lineId: Int? = null,
  val subId: Int = -1,
  val attachments: List<Attachment> = emptyList(),
)

@Serializable data class OutboxResponse(val items: List<OutboxItem>)

@Serializable data class CrashReport(val report: String)

@Serializable data class OutboxReport(val status: String, val error: String? = null)

@Serializable data class SimLine(val subId: Int, val slot: Int? = null, val number: String? = null, val carrier: String? = null)

@Serializable data class LinesRequest(val lines: List<SimLine>)

/** One of this phone's own lines as the server knows it. */
@Serializable data class OwnLine(val id: Int, val subId: Int)

@Serializable data class OwnLinesResponse(val lines: List<OwnLine>)

// ---------- /api/v1 ----------

/** The drawer is the shared Coco sidebar (core:model); messenger views carry a phone line. */
typealias ViewsResponse = SidebarResponse

/** Whether there is more than one phone line: only then is it said which one a conversation is on. */
val ViewsResponse.hasLines: Boolean get() = (groups.firstOrNull { it.id == "lines" }?.views?.size ?: 0) > 1

typealias ViewLine = SidebarLine

@Serializable
data class ConversationItem(
  val id: String,
  val lineId: Int,
  val line: String,
  val address: String,
  val addressKey: String,
  val snippet: String,
  val fromMe: Boolean,
  val lastDate: Long,
  val unread: Int,
  val starred: Boolean,
  val pinned: Boolean,
  val archived: Boolean,
  val draft: String? = null,
  val draftId: String? = null,
  /** What became of the message in [snippet], as in [CloudMessage]. Null where nobody said: a draft, a list kept from before. */
  val status: String? = null,
)

@Serializable data class ConversationList(val view: String, val items: List<ConversationItem>, val hasMore: Boolean, val next: Long? = null)

@Serializable
data class ConversationInfo(
  val id: String,
  val lineId: Int,
  val line: String,
  val lineOnline: Boolean,
  val canSend: Boolean,
  val canOrganize: Boolean,
  val address: String,
  val addressKey: String,
  val unread: Int,
  val readUntil: Long,
  val starred: Boolean,
  val pinned: Boolean,
  val archived: Boolean,
  val draft: String? = null,
)

@Serializable
data class CloudMessage(
  val id: String,
  val date: Long,
  /** Of an MMS, its first line says what is in it: a chat shows [text]. */
  val body: String,
  val type: Int,
  val fromMe: Boolean,
  val status: String,
  val spam: Boolean,
  val trashed: Boolean,
  /** Who wrote it, in a group. */
  val sender: String? = null,
  val attachments: List<Attachment> = emptyList(),
  /** Only for an MMS of this phone. */
  val fetch: Fetch? = null,
) {
  /** Its row on the phone it is from, negative for an MMS (MmsStore). */
  val localId: Long? get() = id.substringAfterLast(':').toLongOrNull()
  /** What was written, without what is shown besides it. */
  val text: String get() = if (fetch != null) "" else if (attachments.isEmpty()) body else body.substringAfter('\n', "")
  val isMms: Boolean get() = (localId ?: 0) < 0
}

@Serializable
data class PendingSend(
  val id: String,
  val body: String,
  val status: String,
  val error: String? = null,
  val createdAt: Long,
  val attachments: List<Attachment> = emptyList(),
)

@Serializable
data class ThreadResponse(
  val conversation: ConversationInfo,
  val messages: List<CloudMessage>,
  val pending: List<PendingSend>,
  val hasMore: Boolean,
)

@Serializable data class Perms(val read: Boolean, val send: Boolean, val organize: Boolean)

@Serializable
data class Line(
  val id: Int,
  val name: String,
  val number: String? = null,
  val carrier: String? = null,
  val slot: Int? = null,
  val subId: Int,
  val deviceId: String,
  val deviceName: String,
  val online: Boolean,
  val lastSeenAt: Long,
  val perms: Perms,
)

@Serializable data class LinesResponse(val lines: List<Line>)

@Serializable
data class StateRequest(
  val read: Boolean? = null,
  val starred: Boolean? = null,
  val archived: Boolean? = null,
  val pinned: Boolean? = null,
  /** With read = true: read only up to this time (a notification's message), not anything newer. */
  val until: Long? = null,
)

@Serializable data class SpamRequest(val spam: Boolean, val until: Long)

@Serializable data class SpamQuestion(val from: String, val text: String)

@Serializable data class SpamAnswer(val spam: Boolean)

@Serializable data class TrashRequest(val trashed: Boolean, val until: Long)

@Serializable data class MessageActionRequest(val ids: List<String>, val action: String)

@Serializable
data class SendRequest(val line: Int, val to: String, val body: String, val clientId: String? = null, val attachments: List<String> = emptyList())

@Serializable data class UploadedPicture(val id: String)

@Serializable data class SendResponse(val id: String, val status: String, val lineId: Int, val conversation: String)

@Serializable data class DraftRequest(val line: Int?, val to: String, val body: String)

@Serializable
data class StateChange(
  val conversation: String,
  val lineId: Int,
  val addressKey: String,
  val readUntil: Long,
  val starred: Boolean,
  val archivedAt: Long? = null,
  val pinned: Boolean,
  val updatedAt: Long,
)

@Serializable
data class FlagChange(
  val id: String,
  val deviceId: String,
  val localId: Long,
  val lineId: Int,
  val addressKey: String,
  val spam: Boolean,
  val trashed: Boolean,
  val updatedAt: Long,
)

@Serializable data class ChangesResponse(val cursor: Long, val states: List<StateChange>, val messages: List<FlagChange>)

@Serializable data class MeUser(val id: Long, val username: String, val kind: String)

@Serializable data class MeResponse(val user: MeUser, val owner: Boolean)

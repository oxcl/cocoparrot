package app.coco.messenger.data

import app.coco.core.model.SidebarGroup
import app.coco.core.model.SidebarLine
import app.coco.core.model.SidebarResponse
import app.coco.core.model.SidebarView
import app.coco.messenger.cloud.CloudMessage
import app.coco.messenger.cloud.ConversationInfo
import app.coco.messenger.cloud.ConversationItem
import app.coco.messenger.cloud.ConversationList
import app.coco.messenger.cloud.SimLine
import app.coco.messenger.cloud.ThreadResponse
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.conversationId

/**
 * The inbox of a phone without an account: the same drawer, lists and chats the server makes (workers/messenger/src/core.ts),
 * by the same rules, from this phone's SMS and what the person did with them ([PhoneState]).
 */
class PhoneInbox(
  /** Newest first. */
  messages: List<SmsMessage>,
  private val marks: Map<String, Marks>,
  hidden: Map<Long, HiddenSms>,
  private val drafts: List<PhoneDraft>,
) {
  private class Sms(val sms: SmsMessage, val spam: Boolean, val trashed: Boolean) {
    val shown get() = !spam && !trashed
    val unread get() = shown && sms.isIncoming && !sms.read
  }

  private class Chat(val key: String, val all: List<Sms>, val marks: Marks) {
    val unread = all.count { it.unread }
    val lastIn = all.firstOrNull { it.shown && it.sms.isIncoming }?.sms?.date ?: 0
    val archived = marks.archivedAt != null && marks.archivedAt >= lastIn
  }

  private val chats: List<Chat> = run {
    val keys = HashMap<String, String>()
    messages.groupBy { m -> keys.getOrPut(m.address) { addressKey(m.address) } }.map { (key, list) ->
      Chat(key, list.map { m -> hidden[m.id]?.takeIf { it.date == m.date }.let { Sms(m, it?.spam == true, it?.trashed == true) } }, marks[key] ?: Marks())
    }
  }

  /** Whether [m] came or went through [sim]. As on the server, one without a known SIM is the first one's. */
  private fun through(m: SmsMessage, sim: Int, sims: List<SimLine>) = m.subId == sim || (m.subId < 0 && sim == sims.firstOrNull()?.subId)

  /** [sims]: the SIM cards in this phone, each a view of its own. */
  fun views(sims: List<SimLine> = emptyList()): SidebarResponse {
    val unread = chats.filter { it.unread > 0 }
    return SidebarResponse(
      listOf(
        SidebarGroup("mailbox", views = listOf(
          SidebarView("inbox", "Inbox", "inbox", unread.count { !it.archived }),
          SidebarView("unread", "Unread", "unread", unread.size),
          SidebarView("starred", "Starred", "star", unread.count { it.marks.starred }),
          SidebarView("all", "All messages", "all"),
          SidebarView("archive", "Archive", "archive"),
        )),
        SidebarGroup("lines", "Phone lines", sims.sortedBy { it.slot }.map { sim ->
          val name = sim.number ?: "SIM ${(sim.slot ?: 0) + 1}"
          SidebarView(SIM_VIEW + sim.subId, name, "sim", unread.count { c -> c.all.any { it.unread && through(it.sms, sim.subId, sims) } }, line = SidebarLine(PHONE, "", sim.number, online = true))
        }),
        SidebarGroup("folders", views = listOf(
          SidebarView("sent", "Sent", "sent"),
          SidebarView("drafts", "Drafts", "drafts", count = drafts.size),
          SidebarView("spam", "Spam", "spam"),
          SidebarView("trash", "Trash", "trash"),
        )),
      ),
    )
  }

  fun list(view: String, sims: List<SimLine> = emptyList()): ConversationList {
    val sim = if (view.startsWith(SIM_VIEW)) view.removePrefix(SIM_VIEW).toIntOrNull() else null
    if (view == "drafts") return ConversationList(view, drafts.map(::draftItem), hasMore = false)
    val inView: (Sms) -> Boolean = when (view) {
      "spam" -> { m -> m.spam && !m.trashed }
      "trash" -> { m -> m.trashed }
      "sent" -> { m -> m.shown && !m.sms.isIncoming }
      else -> { m -> m.shown && (sim == null || through(m.sms, sim, sims)) }
    }
    val typed = drafts.associate { it.key to it.body }
    val items = chats.filter {
      when (view) {
        "inbox" -> !it.archived
        "archive" -> it.archived
        "starred" -> it.marks.starred
        "unread" -> it.unread > 0
        else -> true
      }
    }.mapNotNull { c ->
      val last = c.all.firstOrNull(inView)?.sms ?: return@mapNotNull null
      c to ConversationItem(
        id = conversationId(PHONE, c.key), lineId = PHONE, line = "", address = last.address, addressKey = c.key, snippet = last.body,
        fromMe = !last.isIncoming, status = statusOf(last), lastDate = last.date, unread = c.unread, starred = c.marks.starred, pinned = c.marks.pinnedAt != null,
        archived = c.archived, draft = typed[c.key],
      )
    }
    val byDate = compareByDescending<Pair<Chat, ConversationItem>> { it.second.lastDate }
    val order = if (view == "inbox") compareBy<Pair<Chat, ConversationItem>> { it.first.marks.pinnedAt ?: Long.MAX_VALUE }.then(byDate) else byDate
    return ConversationList(view, items.sortedWith(order).map { it.second }, hasMore = false)
  }

  /** One conversation, or what of it is in the [trash]. [address]: what to call one without messages. */
  fun chat(key: String, address: String, trash: Boolean, idPrefix: String): ThreadResponse {
    val c = chats.firstOrNull { it.key == key } ?: Chat(key, emptyList(), marks[key] ?: Marks())
    return ThreadResponse(
      conversation = ConversationInfo(
        id = conversationId(PHONE, key), lineId = PHONE, line = "", lineOnline = true, canSend = true, canOrganize = true,
        address = c.all.firstOrNull()?.sms?.address ?: address, addressKey = key, unread = c.unread, readUntil = 0,
        starred = c.marks.starred, pinned = c.marks.pinnedAt != null, archived = c.archived,
        draft = drafts.firstOrNull { it.key == key }?.body,
      ),
      messages = c.all.filter { it.trashed == trash }.map { it.sms.toChatMessage(idPrefix, it.spam, it.trashed) }.asReversed(),
      pending = emptyList(),
      hasMore = false,
    )
  }
}

/** The view of one SIM card of this phone, with its Android id after it. The server's are "line:<id>". */
private const val SIM_VIEW = "sim:"

/** A draft as a row of the Drafts list. */
fun draftItem(d: PhoneDraft) = ConversationItem(
  id = conversationId(PHONE, d.key), lineId = PHONE, line = "", address = d.address, addressKey = d.key, snippet = d.body, fromMe = true,
  lastDate = d.updatedAt, unread = 0, starred = false, pinned = false, archived = false, draft = d.body, draftId = d.key,
)

/** What Android's [type] of a message says became of it, in the server's words. */
private fun statusOf(m: SmsMessage) = when (m.type) {
  1 -> "received"
  2 -> if (m.delivered) "delivered" else "sent"
  5 -> "failed"
  else -> "sending"
}

/** An SMS of this phone as a chat's message; the ids are the server's ("deviceId:row"). */
fun SmsMessage.toChatMessage(idPrefix: String, spam: Boolean = false, trashed: Boolean = false) = CloudMessage(
  id = "$idPrefix:$id",
  date = date,
  body = body,
  type = type,
  fromMe = !isIncoming,
  status = statusOf(this),
  spam = spam,
  trashed = trashed,
  sender = sender,
  attachments = attachments,
  fetch = fetch,
)

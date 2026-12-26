package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import app.coco.core.network.ApiException
import app.coco.messenger.data.Change
import app.coco.messenger.data.Contacts
import app.coco.messenger.data.Field
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneDraft
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.data.draftItem
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * What the server gave us, as it will be once it has heard what was done here: lists and chats show a change at once,
 * and keep showing it while the phone is offline. The changes of the phone's own SMS (line PHONE) aren't in here: its
 * lists are made with them (PhoneInbox).
 */

fun ConversationList.with(changes: List<Change>): ConversationList {
  val mine = changes.filter { it.line != PHONE && it.field != Field.Send }.groupBy { conversationId(it.line, it.key) }
  if (mine.isEmpty()) return this
  val changed = items.mapNotNull { item -> mine[item.id]?.fold(item as ConversationItem?) { i, c -> i?.with(c, view) } ?: item.takeIf { it.id !in mine } }
  if (view == "drafts") {
    val known = items.map { it.id }.toSet()
    val new = mine.values.flatten().filter { it.field == Field.Draft && it.value.isNotBlank() && conversationId(it.line, it.key) !in known }.map {
      draftItem(PhoneDraft(it.key, it.address, it.value, it.at)).copy(id = conversationId(it.line, it.key), lineId = it.line)
    }
    return copy(items = (changed + new).sortedByDescending { it.lastDate })
  }
  if (view != "inbox" && !view.startsWith("line:")) return copy(items = changed)
  val (pinned, others) = changed.partition { it.pinned }
  return copy(items = pinned + others.sortedByDescending { it.lastDate })
}

/** This row after the change [c]; null when it leaves [view]. */
private fun ConversationItem.with(c: Change, view: String): ConversationItem? {
  val on = c.value == "true"
  if (view == "drafts" && c.field != Field.Draft) return this
  return when (c.field) {
    Field.Read -> if (c.value == "false") copy(unread = maxOf(unread, 1)) else if (lastDate <= c.value.toLong()) copy(unread = 0) else this
    Field.Starred -> copy(starred = on).takeIf { on || view != "starred" }
    Field.Pinned -> copy(pinned = on)
    Field.Archived -> copy(archived = on).takeIf { if (on) view != "inbox" else view != "archive" }
    // Not a message that came after it.
    Field.Spam -> takeIf { on == (view == "spam") || (on && lastDate > c.at) }
    Field.Trashed -> takeIf { on == (view == "trash") || (on && lastDate > c.at) }
    Field.Draft -> if (view != "drafts") copy(draft = c.value.ifBlank { null }) else if (c.value.isBlank()) null else copy(draft = c.value, snippet = c.value)
    Field.Send -> this
  }
}

fun ThreadResponse.with(changes: List<Change>): ThreadResponse =
  changes.filter { it.line != PHONE && conversationId(it.line, it.key) == conversation.id }.fold(this) { t, c ->
    val on = c.value == "true"
    val conv = t.conversation
    when (c.field) {
      Field.Read -> t.copy(conversation = conv.copy(unread = if (c.value == "false") maxOf(conv.unread, 1) else if (t.messages.all { it.fromMe || it.date <= c.value.toLong() }) 0 else conv.unread))
      Field.Starred -> t.copy(conversation = conv.copy(starred = on))
      Field.Pinned -> t.copy(conversation = conv.copy(pinned = on))
      Field.Archived -> t.copy(conversation = conv.copy(archived = on))
      Field.Spam -> t.copy(messages = t.messages.map { if (on && it.date > c.at) it else it.copy(spam = on) })
      Field.Trashed -> t
      Field.Draft -> t.copy(conversation = conv.copy(draft = c.value.ifBlank { null }))
      Field.Send -> if (t.pending.any { it.id == c.id }) t else t.copy(pending = t.pending + PendingSend(c.id, c.value, "queued", createdAt = c.at))
    }
  }

/** Tells the server what was done on this phone ([PhoneState.changes]), in the order it was done. */
object Unsent {
  private const val TAG = "Unsent"
  private val lock = Mutex()

  /** Those the server has already, but that still cover up what the screens loaded before. */
  private val heard: MutableSet<Long> = ConcurrentHashMap.newKeySet()

  fun allHeard(changes: List<Change>) = changes.all { it.line == PHONE || it.seq in heard }

  /**
   * Throws when the server can't be reached or doesn't know us: what is left stays for the next time. [phoneToo]: also what was
   * done with this phone's SMS while they weren't on the server; only once they are.
   */
  suspend fun send(context: Context, api: CloudApi, phoneToo: Boolean = false) = lock.withLock {
    val phone = PhoneState.get(context)
    val told = ArrayList<Change>()
    var moved = false
    try {
      if (phoneToo) moved = tellHidden(context, phone, api)
      for (c in phone.changes.value) {
        if (c.line == PHONE && !phoneToo) continue
        try {
          if (c.line == PHONE) tellOwn(context, phone, api, c) else tell(api, c)
          Cloud.heard(c)
        } catch (e: ApiException) {
          if (e.isUnauthorized || e.isTemporary) throw e
          refused(context, c, e) // asking again won't help
        }
        heard += c.seq
        told += c
      }
    } finally {
      withContext(NonCancellable) {
        // The screens load what the server says now, and only then the changes stop covering it up: nothing flickers.
        if (told.any { it.line != PHONE }) withTimeoutOrNull(5_000) { runCatching { Cloud.screens.refreshAll() } }
        told.forEach {
          phone.done(it)
          heard -= it.seq
        }
      }
    }
    // What is spam or trash now leaves this phone's SMS.
    if (moved || told.any { it.field == Field.Spam || it.field == Field.Trashed }) CloudSync.pullChanges(context)
  }

  private suspend fun tell(api: CloudApi, c: Change) {
    val on = c.value == "true"
    when (c.field) {
      Field.Read -> api.setState(c.line, c.key, if (c.value == "false") StateRequest(read = false) else StateRequest(read = true, until = c.value.toLong()))
      Field.Starred -> api.setState(c.line, c.key, StateRequest(starred = on))
      Field.Pinned -> api.setState(c.line, c.key, StateRequest(pinned = on))
      Field.Archived -> api.setState(c.line, c.key, StateRequest(archived = on))
      Field.Spam -> api.setSpam(c.line, c.key, on, until = c.at)
      Field.Trashed -> api.setTrashed(c.line, c.key, on, until = c.at)
      Field.Draft -> api.saveDraft(c.line, c.address, c.value)
      Field.Send -> api.send(c.line, c.address, c.value, c.id)
    }
  }

  /** A change to a conversation of this phone's own SMS: as it is now, on each of its lines the conversation is on. */
  private suspend fun tellOwn(context: Context, phone: PhoneState, api: CloudApi, c: Change) {
    val messages = SmsRepository(context).messagesForKey(c.key, Int.MAX_VALUE)
    val lines = messages.mapNotNull { SimLines.lineFor(context, it.subId) }.distinct()
    val marks = phone.marks(c.key)
    val state = when (c.field) {
      Field.Starred -> StateRequest(starred = marks.starred)
      Field.Pinned -> StateRequest(pinned = marks.pinnedAt != null)
      Field.Archived -> StateRequest(archived = marks.archivedAt != null && marks.archivedAt >= (Cloud.shownIncoming(phone, messages).lastOrNull()?.date ?: 0))
      Field.Draft -> return api.saveDraft(lines.firstOrNull(), c.address, phone.draft(c.key)?.body.orEmpty())
      else -> return
    }
    lines.forEach { api.setState(it, c.key, state) }
  }

  /** This phone's SMS that went to Spam or Trash without the server knowing; whether there were any. */
  private suspend fun tellHidden(context: Context, phone: PhoneState, api: CloudApi): Boolean {
    val deviceId = CloudConfig(context).deviceId ?: return false
    val untold = phone.untoldHidden()
    if (untold.isEmpty()) return false
    val there = SmsRepository(context).messagesByIds(untold.map { it.id }).associate { it.id to it.date }
    val (known, gone) = untold.partition { there[it.id] == it.date }
    gone.forEach { phone.forget(it.id) }
    for ((action, some) in listOf("spam" to known.filter { it.spam }, "trash" to known.filter { it.trashed })) {
      some.chunked(300).forEach { part -> api.messageAction(part.map { "$deviceId:${it.id}" }, action) }
    }
    phone.told(known.map { it.id })
    return known.isNotEmpty()
  }

  private fun refused(context: Context, c: Change, e: ApiException) {
    Log.w(TAG, "${c.field} refused: ${e.status}")
    if (e.isForbidden) CloudConfig(context).lastError = "Not allowed: your account lacks that permission"
    if (c.field == Field.Send) Cloud.notice("Your message to ${Contacts.nameOf(context, c.address)} wasn't sent: ${e.message}")
  }
}

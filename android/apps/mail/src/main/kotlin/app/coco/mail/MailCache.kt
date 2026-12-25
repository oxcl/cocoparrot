package app.coco.mail

import app.coco.core.ai.PushTranslation
import app.coco.core.items.CocoItem
import app.coco.core.items.dataString
import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.core.store.ItemBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A mail as the shared item (docs/SHARED.md §1): id "<accountId>:<messageId>", thread "<accountId>:<threadId>", and,
 * as the server sends it, the whole row in [CocoItem.data].
 */
fun MailItem.toCocoItem(): CocoItem = CocoItem(
  app = MAIL_APP,
  id = "$account_id:$id",
  container = account_id.toString(),
  containerName = account_email,
  thread = "$account_id:${thread_id ?: id}",
  date = internal_date,
  title = subject.orEmpty(),
  who = from_addr.orEmpty(),
  snippet = snippet.orEmpty(),
  unread = unread == 1,
  // As the server has it: what the person sent, and their drafts.
  fromMe = "SENT" in labels || "DRAFT" in labels,
  data = CocoJson.encodeToJsonElement(MailItem.serializer(), this).jsonObject,
)

/**
 * The mail list's row from a shared item (a search hit, a cached row). The envelope is authoritative (the cache
 * updates read state there); the fields only mail has (recipient, tier) come from [CocoItem.data]. A translated
 * notification's item gives the mail as it was written: a translation is never stored or opened as the mail.
 */
fun CocoItem.toMailItem(): MailItem = with(PushTranslation.original(this)) {
  MailItem(
    account_id = container.toIntOrNull() ?: id.substringBefore(':').toIntOrNull() ?: 0,
    account_email = containerName,
    id = id.substringAfter(':'),
    thread_id = thread.substringAfter(':').takeIf { it.isNotEmpty() },
    internal_date = date,
    subject = title.ifEmpty { null },
    from_addr = who.ifEmpty { null },
    to_addr = dataString("to_addr"),
    snippet = snippet.ifEmpty { null },
    unread = if (unread) 1 else 0,
    tier = dataString("tier"),
    labels = (data["labels"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
  )
}

/** Mail's own `key:value` search filters (docs/SHARED.md §2), beside from:, to:, in: and is:unread. */
val MAIL_QUERY_KEYS = listOf("tier", "account")

/** The store key of a list the user can open: a smart view, or one account's folder. */
fun View.listKey(): String = if (account == null) "view:$key" else "account:$account:${folderId ?: key}"

/**
 * Mail's use of the shared on-device cache (core:store): lazy but greedy. Every list page shown, every message body
 * opened or prefetched and every search hit is kept, so a view and a message open instantly and work offline; the
 * network then refreshes them.
 */
class MailCache(private val store: CocoStore, private val api: MailApi) {
  /** The view as last seen, or empty. */
  suspend fun list(view: View): List<MailItem> = io { store.list(MAIL_APP, view.listKey()).map { it.toMailItem() } }

  /** One page of [view] as just loaded: page 1 replaces the cached list, later pages append. */
  suspend fun putList(view: View, items: List<MailItem>, append: Boolean) {
    io { store.putList(MAIL_APP, view.listKey(), items.map { it.toCocoItem() }, append) }
  }

  /** The full message if it was ever loaded. */
  suspend fun cachedMessage(account: Int, id: String): FullMessage? = io { decoded(store.body(MAIL_APP, "$account:$id")) }

  /** The full message from the server, kept (with its plain text, so search finds it by body offline). */
  suspend fun message(item: MailItem): FullMessage {
    val m = api.message(item.account_id, item.id)
    io { store.put(item.copy(unread = if (m.unread) 1 else 0, labels = m.labels).toCocoItem(), ItemBody(plainBody(m), encoded(m))) }
    return m
  }

  /** Read or unread here: the cached row and message follow at once. */
  suspend fun setSeen(item: MailItem, seen: Boolean) {
    io { store.setUnread(MAIL_APP, listOf(item.storeId()), !seen) }
    updateMessage(item) { m -> m.copy(labels = if (seen) m.labels - "UNREAD" else (m.labels - "UNREAD") + "UNREAD") }
  }

  /** Changes the cached copy of an opened message (a label added here). */
  suspend fun updateMessage(item: MailItem, transform: (FullMessage) -> FullMessage) {
    io {
      val body = store.body(MAIL_APP, item.storeId())
      val m = decoded(body)
      if (body != null && m != null) store.putBody(MAIL_APP, item.storeId(), body.copy(content = encoded(transform(m))))
    }
  }

  /** The conversation of [item] as last seen. */
  suspend fun thread(item: MailItem): List<MailItem> = io { store.list(MAIL_APP, item.threadKey()).map { it.toMailItem() } }

  /** The conversation of [item] from the server, kept. */
  suspend fun loadThread(item: MailItem): List<MailItem> {
    val items = api.thread(item.account_id, item.id)
    io { store.putList(MAIL_APP, item.threadKey(), items.map { it.toCocoItem() }, append = false) }
    return items
  }

  private fun MailItem.threadKey() = "thread:${storeId()}"

  /** Archived or trashed: gone from the cached [view] (still found by search, where the server says so). */
  suspend fun removeFromList(view: View, item: MailItem) {
    io { store.removeFromList(MAIL_APP, view.listKey(), listOf(item.storeId())) }
  }

  /** Signed out: nothing of the account stays on the phone. */
  suspend fun clear() {
    io { store.clear() }
  }

  private fun MailItem.storeId() = "$account_id:$id"

  private fun encoded(m: FullMessage) = CocoJson.encodeToString(FullMessage.serializer(), m)

  private fun decoded(body: ItemBody?): FullMessage? =
    body?.content?.let { runCatching { CocoJson.decodeFromString(FullMessage.serializer(), it) }.getOrNull() }

  private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}

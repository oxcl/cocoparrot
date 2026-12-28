package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import app.coco.core.items.CocoItem
import app.coco.core.items.dataInt
import app.coco.core.items.dataString
import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.messenger.notify.SMS_APP
import app.coco.messenger.data.Attachment
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The last fetched copy of each conversation, so a chat (or Peek) draws before the network answers and works offline.
 * Its messages live in the shared on-device cache (core:store) as items, where search finds them; the conversation's
 * header (line, state, pending sends, paging) is a value beside them. The most recent few are also held in memory for
 * a first frame without any disk access.
 */
object ThreadCache {
  private const val TAG = "ThreadCache"
  private const val MEMORY = 30

  private val memory = object : LinkedHashMap<String, ThreadResponse>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ThreadResponse>) = size > MEMORY
  }

  /** Memory only: safe on the main thread (a first frame). */
  fun peek(lineId: Int, key: String): ThreadResponse? = synchronized(memory) { memory[conversationId(lineId, key)] }

  /** From memory or the store: call off the main thread. */
  fun get(context: Context, lineId: Int, key: String): ThreadResponse? {
    peek(lineId, key)?.let { return it }
    val id = conversationId(lineId, key)
    val t = runCatching { read(CocoStore.get(context), id) }.onFailure { Log.w(TAG, "Couldn't read $id", it) }.getOrNull() ?: return null
    synchronized(memory) { memory[id] = t }
    return t
  }

  /** Keeps a copy fresh from the server: call off the main thread. */
  fun put(context: Context, thread: ThreadResponse) {
    synchronized(memory) { memory[thread.conversation.id] = thread }
    runCatching { write(CocoStore.get(context), thread) }.onFailure { Log.w(TAG, "Couldn't cache ${thread.conversation.id}", it) }
  }

  /** Forgets one conversation (moved to spam or trash: no longer shown or found on this phone). Off the main thread. */
  fun forget(context: Context, lineId: Int, key: String) {
    val id = conversationId(lineId, key)
    synchronized(memory) { memory.remove(id) }
    runCatching {
      val store = CocoStore.get(context)
      store.replaceThread(SMS_APP, id, emptyList(), Long.MIN_VALUE)
      store.removeValue(SMS_APP, headerKey(id))
    }.onFailure { Log.w(TAG, "Couldn't forget $id", it) }
  }

  /** Forgets every conversation (and everything else in the store: this is sign-out). */
  fun clear(context: Context) {
    synchronized(memory) { memory.clear() }
    CocoStore.get(context).clear()
  }

  /** What the store keeps beside a conversation's messages. */
  @Serializable
  internal data class Header(
    val conversation: ConversationInfo,
    val pending: List<PendingSend>,
    val hasMore: Boolean,
    /** The oldest message of the copy: older cached messages (search hits) aren't part of it. */
    val since: Long,
    /** Spam and trashed messages: shown in the chat, but not searchable items. */
    val hidden: List<CloudMessage>,
  )

  internal fun write(store: CocoStore, thread: ThreadResponse) {
    val c = thread.conversation
    val (hidden, shown) = thread.messages.partition { it.spam || it.trashed }
    // The whole conversation (no more pages): any other cached message of it is gone from the server.
    val since = if (thread.hasMore) thread.messages.minOfOrNull { it.date } ?: Long.MAX_VALUE else Long.MIN_VALUE
    store.replaceThread(SMS_APP, c.id, shown.map { it.toCocoItem(c) }, since)
    store.putValue(SMS_APP, headerKey(c.id), CocoJson.encodeToString(Header.serializer(), Header(c, thread.pending, thread.hasMore, since, hidden)))
  }

  internal fun read(store: CocoStore, id: String): ThreadResponse? {
    val header = store.value(SMS_APP, headerKey(id))?.let { CocoJson.decodeFromString(Header.serializer(), it) } ?: return null
    val messages = store.thread(SMS_APP, id, header.since).map { it.toCloudMessage() }
    return ThreadResponse(header.conversation, (messages + header.hidden).sortedBy { it.date }, header.pending, header.hasMore)
  }

  private fun headerKey(id: String) = "conversation:$id"
}

/** A message of a cloud conversation as the shared item (docs/SHARED.md §1). */
fun CloudMessage.toCocoItem(c: ConversationInfo): CocoItem = CocoItem(
  app = SMS_APP,
  id = id,
  container = c.lineId.toString(),
  containerName = c.line,
  thread = c.id,
  date = date,
  title = c.address,
  who = c.address,
  snippet = body,
  unread = !fromMe && date > c.readUntil,
  fromMe = fromMe,
  data = buildJsonObject {
    put("lineId", c.lineId)
    put("addressKey", c.addressKey)
    put("address", c.address)
    put("type", type)
    put("status", status)
    sender?.let { put("sender", it) }
    if (attachments.isNotEmpty()) put("attachments", CocoJson.encodeToJsonElement(ATTACHMENTS, attachments))
  },
)

/** Back from the store (or a search hit) into a chat bubble. */
fun CocoItem.toCloudMessage(): CloudMessage = CloudMessage(
  id = id,
  date = date,
  body = snippet,
  type = dataInt("type") ?: if (fromMe) 2 else 1,
  fromMe = fromMe,
  status = dataString("status") ?: if (fromMe) "sent" else "received",
  spam = false,
  trashed = false,
  sender = dataString("sender"),
  attachments = data["attachments"]?.let { CocoJson.decodeFromJsonElement(ATTACHMENTS, it) }.orEmpty(),
)

private val ATTACHMENTS = ListSerializer(Attachment.serializer())

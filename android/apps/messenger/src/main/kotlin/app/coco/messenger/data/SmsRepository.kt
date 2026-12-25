package app.coco.messenger.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony.Sms
import android.util.Log
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.addressKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class SmsMessage(
  val id: Long,
  val threadId: Long,
  val address: String,
  val body: String,
  val date: Long,
  val type: Int,
  val read: Boolean,
  /** SIM subscription the message went through; -1 if unknown. */
  val subId: Int = -1,
) {
  val isIncoming get() = type == Sms.MESSAGE_TYPE_INBOX
}

data class Conversation(val threadId: Long, val address: String, val snippet: String, val date: Long, val unread: Int, val lastIsIncoming: Boolean)

/** Reads and writes the system SMS database (only the default SMS app may write). */
class SmsRepository(context: Context) {
  private val app = context.applicationContext
  private val resolver = app.contentResolver

  private val projection = arrayOf(Sms._ID, Sms.THREAD_ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.TYPE, Sms.READ, Sms.SUBSCRIPTION_ID)
  private val basicProjection = projection.copyOfRange(0, 7)

  /** Emits once immediately and again whenever the SMS database changes. */
  private fun changes(): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        trySend(Unit)
      }
    }
    resolver.registerContentObserver(Uri.parse("content://sms"), true, observer)
    trySend(Unit)
    awaitClose { resolver.unregisterContentObserver(observer) }
  }.conflate()

  fun observeConversations(): Flow<List<Conversation>> = changes().map { conversations() }.flowOn(Dispatchers.IO)

  fun observeThread(threadId: Long): Flow<List<SmsMessage>> = changes().map { messages(threadId) }.flowOn(Dispatchers.IO)

  fun conversations(): List<Conversation> {
    val latest = LinkedHashMap<Long, SmsMessage>()
    val unread = HashMap<Long, Int>()
    query(null, null, "${Sms.DATE} DESC").forEach { m ->
      latest.putIfAbsent(m.threadId, m)
      if (m.isIncoming && !m.read) unread[m.threadId] = (unread[m.threadId] ?: 0) + 1
    }
    return latest.values.map {
      Conversation(it.threadId, it.address, it.body, it.date, unread[it.threadId] ?: 0, it.isIncoming)
    }
  }

  fun messages(threadId: Long): List<SmsMessage> = query("${Sms.THREAD_ID} = ?", arrayOf(threadId.toString()), "${Sms.DATE} ASC")

  fun messagesByIds(ids: Collection<Long>): List<SmsMessage> =
    if (ids.isEmpty()) emptyList() else query("${Sms._ID} IN (${ids.joinToString(",")})", null, null)

  /** Messages with a row id greater than [afterId], oldest first (used for cloud sync). */
  fun messagesAfter(afterId: Long, limit: Int): List<SmsMessage> =
    query("${Sms._ID} > ?", arrayOf(afterId.toString()), "${Sms._ID} ASC LIMIT $limit")

  fun message(id: Long): SmsMessage? = messagesByIds(listOf(id)).firstOrNull()

  /** Recent messages whose address normalizes to [key] (see cloud addressKey), oldest first. */
  fun messagesForKey(key: String, limit: Int = 300): List<SmsMessage> {
    val numeric = key.all { it.isDigit() }
    val (selection, arg) =
      if (numeric) "REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(${Sms.ADDRESS}, ' ', ''), '-', ''), '(', ''), ')', ''), '.', '') LIKE ?" to "%${key.takeLast(7)}"
      else "LOWER(REPLACE(${Sms.ADDRESS}, ' ', '')) = ?" to key
    return query(selection, arrayOf(arg), "${Sms.DATE} DESC LIMIT $limit")
      .filter { addressKey(it.address) == key }
      .reversed()
  }

  /** Every SMS, newest first (the local search index). */
  fun allForSearch(): List<SmsMessage> = query(null, null, "${Sms.DATE} DESC")

  fun unreadIncoming(): List<SmsMessage> =
    query("${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX} AND ${Sms.READ} = 0", null, null)

  fun insertIncoming(address: String, body: String, sentAt: Long, subscriptionId: Int): Long {
    val values = ContentValues().apply {
      put(Sms.ADDRESS, address)
      put(Sms.BODY, body)
      put(Sms.DATE, System.currentTimeMillis())
      put(Sms.DATE_SENT, sentAt)
      put(Sms.READ, 0)
      put(Sms.SEEN, 0)
      put(Sms.TYPE, Sms.MESSAGE_TYPE_INBOX)
      put(Sms.SUBSCRIPTION_ID, subscriptionId)
    }
    return ContentUris.parseId(resolver.insert(Sms.Inbox.CONTENT_URI, values)!!)
  }

  fun insertOutgoing(address: String, body: String, subId: Int = -1): Long {
    val values = ContentValues().apply {
      if (subId >= 0) put(Sms.SUBSCRIPTION_ID, subId)
      put(Sms.ADDRESS, address)
      put(Sms.BODY, body)
      put(Sms.DATE, System.currentTimeMillis())
      put(Sms.READ, 1)
      put(Sms.SEEN, 1)
      put(Sms.TYPE, Sms.MESSAGE_TYPE_OUTBOX)
    }
    return ContentUris.parseId(resolver.insert(Sms.CONTENT_URI, values)!!)
  }

  fun setType(id: Long, type: Int) {
    resolver.update(uri(id), ContentValues().apply { put(Sms.TYPE, type) }, null, null)
  }

  /** Marks the given messages read; returns the ids that changed. */
  fun markRead(ids: Collection<Long>): List<Long> {
    val unread = messagesByIds(ids).filter { !it.read }.map { it.id }
    if (unread.isNotEmpty()) {
      val values = ContentValues().apply {
        put(Sms.READ, 1)
        put(Sms.SEEN, 1)
      }
      resolver.update(Sms.CONTENT_URI, values, "${Sms._ID} IN (${unread.joinToString(",")})", null)
    }
    return unread
  }

  fun markThreadRead(threadId: Long): List<Long> = markRead(messages(threadId).filter { !it.read }.map { it.id })

  fun delete(id: Long) {
    resolver.delete(uri(id), null, null)
    // SMS row ids aren't AUTOINCREMENT: the next SMS can reuse this id, so make sure it gets uploaded.
    val config = CloudConfig(app)
    if (config.lastUploadedId >= id) config.lastUploadedId = id - 1
  }

  private fun uri(id: Long) = ContentUris.withAppendedId(Sms.CONTENT_URI, id)

  /** Never drafts: another SMS app may have left some, often without an address. Coco's own are in the cloud. */
  private fun query(where: String?, args: Array<String>?, order: String?): List<SmsMessage> {
    val selection = "${Sms.TYPE} <> ${Sms.MESSAGE_TYPE_DRAFT}" + where?.let { " AND ($it)" }.orEmpty()
    return try {
      try {
        resolver.query(Sms.CONTENT_URI, projection, selection, args, order)?.use { it.toMessages() } ?: emptyList()
      } catch (e: IllegalArgumentException) {
        // A phone whose SMS provider has no sub_id column.
        resolver.query(Sms.CONTENT_URI, basicProjection, selection, args, order)?.use { it.toMessages() } ?: emptyList()
      }
    } catch (e: SecurityException) {
      // Some phones (e.g. Xiaomi) withhold READ_SMS even from the default SMS app; the UI asks for it.
      Log.w("SmsRepository", "No permission to read SMS", e)
      emptyList()
    }
  }

  private fun Cursor.toMessages(): List<SmsMessage> {
    val out = ArrayList<SmsMessage>(count)
    while (moveToNext()) {
      out += SmsMessage(
        id = getLong(0),
        threadId = getLong(1),
        address = getString(2)?.ifBlank { null } ?: "Unknown sender",
        body = getString(3) ?: "",
        date = getLong(4),
        type = getInt(5),
        read = getInt(6) != 0,
        subId = if (columnCount > 7 && !isNull(7)) getInt(7) else -1,
      )
    }
    return out
  }
}

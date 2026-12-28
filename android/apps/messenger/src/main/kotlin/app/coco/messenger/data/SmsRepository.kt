package app.coco.messenger.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.util.Log
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.groupOf
import app.coco.messenger.mms.MmsStore
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** An SMS or MMS of this phone. An MMS has a negative [id] (MmsStore). */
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
  /** Of a group's message: who wrote it. [address] is the whole group. */
  val sender: String? = null,
  val attachments: List<Attachment> = emptyList(),
  /** An MMS that isn't downloaded. */
  val fetch: Fetch? = null,
  /** The other phone has it, as far as its network said so. */
  val delivered: Boolean = false,
) {
  val isIncoming get() = type == Sms.MESSAGE_TYPE_INBOX
}

/** Reads and writes the system SMS and MMS databases (only the default SMS app may write). */
class SmsRepository(context: Context) {
  private val app = context.applicationContext
  private val resolver = app.contentResolver
  private val mms = MmsStore(app)

  private val projection = arrayOf(Sms._ID, Sms.THREAD_ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.TYPE, Sms.READ, Sms.SUBSCRIPTION_ID, Sms.STATUS)
  private val basicProjection = projection.copyOfRange(0, 7)

  /** Emits once immediately and again whenever one of the databases changes. */
  fun changes(): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        trySend(Unit)
      }
    }
    resolver.registerContentObserver(Uri.parse("content://sms"), true, observer)
    resolver.registerContentObserver(Uri.parse("content://mms"), true, observer)
    trySend(Unit)
    awaitClose { resolver.unregisterContentObserver(observer) }
  }.conflate()

  fun messagesByIds(ids: Collection<Long>): List<SmsMessage> {
    val (ofMms, ofSms) = ids.partition { it < 0 }
    return (if (ofSms.isEmpty()) emptyList() else query("${Sms._ID} IN (${ofSms.joinToString(",")})", null, null)) + mms.byIds(ofMms)
  }

  /** SMS with a row id greater than [afterId], oldest first (used for cloud sync). */
  fun messagesAfter(afterId: Long, limit: Int): List<SmsMessage> =
    query("${Sms._ID} > ?", arrayOf(afterId.toString()), "${Sms._ID} ASC LIMIT $limit")

  /** The same for MMS, whose ids go down. */
  fun mmsAfter(afterId: Long, limit: Int): List<SmsMessage> = mms.after(afterId, limit)

  /** What is in [a], a file of an MMS here; null if it can't be read or is larger than [most] bytes. */
  fun file(a: Attachment, most: Int): ByteArray? = runCatching {
    val file = ByteArrayOutputStream()
    resolver.openInputStream(Uri.parse(a.uri))!!.use { from ->
      val piece = ByteArray(64 * 1024)
      while (file.size() <= most) file.write(piece, 0, from.read(piece).takeIf { it >= 0 } ?: break)
    }
    file.toByteArray().takeIf { it.isNotEmpty() && it.size <= most }
  }.getOrNull()

  fun message(id: Long): SmsMessage? = messagesByIds(listOf(id)).firstOrNull()

  /** The newest [limit] messages whose address normalizes to [key] (see cloud addressKey), oldest first. */
  fun messagesForKey(key: String, limit: Int = 300): List<SmsMessage> {
    val ofMms = mms.all().filter { addressKey(it.address) == key }
    if (groupOf(key) != null) return ofMms.take(limit).reversed()
    val numeric = key.all { it.isDigit() }
    val (selection, arg) =
      if (numeric) "REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(${Sms.ADDRESS}, ' ', ''), '-', ''), '(', ''), ')', ''), '.', '') LIKE ?" to "%${key.takeLast(7)}"
      else "LOWER(REPLACE(${Sms.ADDRESS}, ' ', '')) = ?" to key
    val ofSms = query(selection, arrayOf(arg), "${Sms.DATE} DESC LIMIT $limit").filter { addressKey(it.address) == key }
    return newestFirst(ofSms, ofMms).take(limit).reversed()
  }

  /** Every message, newest first. */
  fun all(): List<SmsMessage> = newestFirst(query(null, null, "${Sms.DATE} DESC"), mms.all())

  private fun newestFirst(a: List<SmsMessage>, b: List<SmsMessage>) = if (b.isEmpty()) a else (a + b).sortedByDescending { it.date }

  fun unreadIncoming(): List<SmsMessage> =
    query("${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX} AND ${Sms.READ} = 0", null, null) + mms.unreadIncoming()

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

  /** What the network said about the way to the other phone. */
  fun setDelivery(id: Long, status: Int) {
    resolver.update(uri(id), ContentValues().apply { put(Sms.STATUS, status) }, null, null)
  }

  /** Marks the given messages read; returns the ids that changed. */
  fun markRead(ids: Collection<Long>): List<Long> {
    val unread = messagesByIds(ids).filter { !it.read }.map { it.id }
    val (ofMms, ofSms) = unread.partition { it < 0 }
    mms.setRead(ofMms, true)
    if (ofSms.isNotEmpty()) {
      val values = ContentValues().apply {
        put(Sms.READ, 1)
        put(Sms.SEEN, 1)
      }
      resolver.update(Sms.CONTENT_URI, values, "${Sms._ID} IN (${ofSms.joinToString(",")})", null)
    }
    return unread
  }

  fun markUnread(id: Long) {
    if (id < 0) mms.setRead(listOf(id), false)
    else resolver.update(uri(id), ContentValues().apply { put(Sms.READ, 0) }, null, null)
  }

  fun delete(id: Long) {
    if (id < 0) mms.delete(id) else resolver.delete(uri(id), null, null)
    PhoneState.get(app).forget(id)
    // Row ids aren't AUTOINCREMENT: the next message can reuse this one, so make sure it gets uploaded.
    val config = CloudConfig(app)
    if (id < 0) {
      if (config.lastUploadedMmsId <= id) config.lastUploadedMmsId = maxOf(config.lastUploadedMmsId, -highestId(Mms.CONTENT_URI))
    } else if (config.lastUploadedId >= id) config.lastUploadedId = minOf(config.lastUploadedId, highestId(Sms.CONTENT_URI))
  }

  private fun highestId(of: Uri): Long = resolver.query(of, arrayOf(Sms._ID), null, null, "${Sms._ID} DESC LIMIT 1")?.use { if (it.moveToFirst()) it.getLong(0) else 0 } ?: 0

  private fun uri(id: Long) = ContentUris.withAppendedId(Sms.CONTENT_URI, id)

  /** Never drafts: another SMS app may have left some, often without an address. Coco keeps its own ([PhoneState]). */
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
        delivered = columnCount > 8 && !isNull(8) && getInt(8) == Sms.STATUS_COMPLETE,
      )
    }
    return out
  }
}

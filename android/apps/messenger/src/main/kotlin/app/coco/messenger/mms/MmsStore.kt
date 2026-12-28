package app.coco.messenger.mms

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Mms
import android.provider.Telephony.Threads
import android.util.Log
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.data.Attachment
import app.coco.messenger.data.Fetch
import app.coco.messenger.data.SmsMessage
import java.util.concurrent.ConcurrentHashMap

/** Who an MMS is with: one person, or a group ([sender] says who of it wrote). Both as `address` of a conversation. */
data class MmsPeople(val address: String, val sender: String?)

/**
 * The people of an MMS. The network sends a group's message to everyone in it, the owner included: [own] are the keys of
 * the owner's numbers, as far as the phone knows them.
 */
fun mmsPeople(from: String?, to: List<String>, own: Set<String>): MmsPeople {
  // To one person: that is the owner, whatever the SIM says its number is.
  val others = if (from != null && to.size <= 1) emptyList() else to.filter { addressKey(it) !in own }
  val people = (listOfNotNull(from) + others).distinctBy { addressKey(it) }.sortedBy { addressKey(it) }
  return when (people.size) {
    0 -> MmsPeople(to.firstOrNull() ?: "Unknown sender", null)
    1 -> MmsPeople(people[0], null)
    else -> MmsPeople(people.joinToString(", "), from)
  }
}

/** What an MMS says where only text fits: a list, a notification, another device. */
fun mmsSummary(attachments: List<Attachment>, text: String): String {
  val what = attachments.groupingBy { it.kind }.eachCount().map { (kind, n) -> if (n == 1) kind.one else "$n ${kind.many}" }.joinToString(", ")
  return listOf(what, text).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "Empty message" }
}

/**
 * Android's MMS database, as [SmsMessage]s. MMS and SMS count their rows separately, so an MMS has the negative of its
 * row as id.
 */
class MmsStore(context: Context) {
  private val app = context.applicationContext
  private val resolver: ContentResolver = app.contentResolver

  private class Row(
    val id: Long, val threadId: Long, val date: Long, val box: Int, val read: Boolean, val subId: Int, val type: Int, val subject: String?,
    val expiresAt: Long?,
  )

  /** What a message consists of besides its row; it doesn't change once it is downloaded. */
  private class Detail(val date: Long, val type: Int, val from: String?, val to: List<String>, val text: String, val attachments: List<Attachment>)

  // ---------- Reading ----------

  /** Newest first. */
  fun all(): List<SmsMessage> = messages(rows(null, "${Mms.DATE} DESC"))

  fun byIds(ids: Collection<Long>): List<SmsMessage> =
    if (ids.isEmpty()) emptyList() else messages(rows("${Mms._ID} IN (${ids.joinToString(",") { "${-it}" }})", null))

  /** Those after the one with [id] (0: from the start), oldest first. */
  fun after(id: Long, limit: Int): List<SmsMessage> = messages(rows("${Mms._ID} > ${-id}", "${Mms._ID} ASC LIMIT $limit"))

  fun unreadIncoming(): List<SmsMessage> = messages(rows("${Mms.MESSAGE_BOX} = ${Mms.MESSAGE_BOX_INBOX} AND ${Mms.READ} = 0", null))

  /** Never drafts, nor reports: only messages, downloaded or not. */
  private fun rows(where: String?, order: String?): List<Row> = read {
    val columns = arrayOf(
      Mms._ID, Mms.THREAD_ID, Mms.DATE, Mms.MESSAGE_BOX, Mms.READ, Mms.SUBSCRIPTION_ID, Mms.MESSAGE_TYPE, Mms.SUBJECT, Mms.SUBJECT_CHARSET, Mms.EXPIRY,
    )
    val selection = "${Mms.MESSAGE_BOX} <> ${Mms.MESSAGE_BOX_DRAFTS} AND ${Mms.MESSAGE_TYPE} IN ($SENT, $NOTICE, $DOWNLOADED)" + where?.let { " AND ($it)" }.orEmpty()
    resolver.query(Mms.CONTENT_URI, columns, selection, null, order)?.use { c ->
      List(c.count) {
        c.moveToNext()
        Row(
          c.getLong(0), c.getLong(1), c.getLong(2) * 1000, c.getInt(3), c.getInt(4) != 0, if (c.isNull(5)) -1 else c.getInt(5), c.getInt(6),
          c.getString(7)?.let { subject(it, c.getInt(8)) }, c.getLong(9).takeIf { it > 0 }?.let { it * 1000 },
        )
      }
    }
  }.orEmpty()

  private fun messages(rows: List<Row>): List<SmsMessage> {
    if (rows.isEmpty()) return emptyList()
    rows.filter { r -> details[r.id].let { it == null || it.date != r.date || it.type != r.type } }.chunked(500).forEach(::readDetails)
    val own = SimLines.ownNumbers(app)
    val now = System.currentTimeMillis()
    return rows.mapNotNull { r ->
      val d = details[r.id] ?: return@mapNotNull null
      val incoming = r.box == Mms.MESSAGE_BOX_INBOX
      val people = mmsPeople(d.from.takeIf { incoming }, d.to, own)
      val fetch = when {
        r.type != NOTICE -> null
        MmsDownload.running(-r.id) -> Fetch.Running
        r.expiresAt != null && r.expiresAt < now -> Fetch.Expired
        else -> Fetch.Waiting
      }
      val text = listOfNotNull(r.subject, d.text.ifEmpty { null }).joinToString("\n")
      SmsMessage(
        id = -r.id, threadId = r.threadId, address = people.address, body = fetch?.text ?: mmsSummary(d.attachments, text), date = r.date,
        type = r.box, read = r.read, subId = r.subId, sender = people.sender.takeIf { incoming }, attachments = d.attachments, fetch = fetch,
        text = if (fetch != null) "" else text,
      )
    }
  }

  private fun readDetails(rows: List<Row>) {
    class Parts(val text: StringBuilder = StringBuilder(), val attachments: MutableList<Attachment> = ArrayList())
    val parts = HashMap<Long, Parts>()
    read {
      resolver.query(
        PARTS, arrayOf(Mms.Part.MSG_ID, Mms.Part._ID, Mms.Part.CONTENT_TYPE, Mms.Part.TEXT),
        "${Mms.Part.MSG_ID} IN (${rows.joinToString(",") { "${it.id}" }})", null, "${Mms.Part._ID} ASC",
      )?.use { c ->
        while (c.moveToNext()) {
          val p = parts.getOrPut(c.getLong(0)) { Parts() }
          when (val type = c.getString(2).orEmpty()) {
            "application/smil" -> Unit // how an old phone would lay the message out
            "text/plain" -> c.getString(3)?.trim()?.ifEmpty { null }?.let { p.text.append(if (p.text.isEmpty()) "" else "\n").append(it) }
            else -> p.attachments += Attachment(ContentUris.withAppendedId(PARTS, c.getLong(1)).toString(), type)
          }
        }
      }
    } ?: return
    for (r in rows) {
      var from: String? = null
      val to = ArrayList<String>()
      read {
        resolver.query(uri(r.id, "addr"), arrayOf(Mms.Addr.ADDRESS, Mms.Addr.TYPE), null, null, null)?.use { c ->
          while (c.moveToNext()) {
            // The placeholder stands for "me", in what this phone sent.
            val address = c.getString(0)?.trim()?.takeIf { it.isNotEmpty() && it != "insert-address-token" } ?: continue
            when (c.getInt(1)) {
              FROM -> from = address
              TO, CC -> to += address
            }
          }
        }
      }
      val p = parts[r.id] ?: Parts()
      details[r.id] = Detail(r.date, r.type, from, to, p.text.toString(), p.attachments)
    }
  }

  // ---------- Writing (only the default SMS app may) ----------

  /** Keeps the notice of a message until it is downloaded. The network repeats itself: then it is the one kept before. */
  fun keepNotice(n: MmsNotice, subId: Int): Long = synchronized(LOCK) {
    known(n)?.let { return -it }
    val id = ContentUris.parseId(resolver.insert(Mms.Inbox.CONTENT_URI, ContentValues().apply {
      put(Mms.MESSAGE_TYPE, NOTICE)
      put(Mms.MMS_VERSION, VERSION)
      put(Mms.DATE, System.currentTimeMillis() / 1000)
      put(Mms.READ, 0)
      put(Mms.SEEN, 0)
      put(Mms.CONTENT_LOCATION, n.location)
      put(Mms.TRANSACTION_ID, n.transaction)
      n.expiresAt?.let { put(Mms.EXPIRY, it / 1000) }
      n.size?.let { put(Mms.MESSAGE_SIZE, it) }
      put(Mms.SUBSCRIPTION_ID, subId)
      put(Mms.THREAD_ID, thread(listOfNotNull(n.from)))
    })!!)
    n.from?.let { address(id, it, FROM) }
    -id
  }

  private fun known(n: MmsNotice): Long? =
    resolver.query(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.CONTENT_LOCATION} = ? AND ${Mms.TRANSACTION_ID} = ? AND ${Mms.MESSAGE_TYPE} IN ($NOTICE, $DOWNLOADED)", arrayOf(n.location, n.transaction), null)
      ?.use { if (it.moveToFirst()) it.getLong(0) else null }

  class Waiting(val location: String, val transaction: String, val subId: Int, val expiresAt: Long?)

  /** Where to get the message with [id]; null once it is there (or gone). */
  fun waiting(id: Long): Waiting? =
    resolver.query(uri(-id), arrayOf(Mms.CONTENT_LOCATION, Mms.TRANSACTION_ID, Mms.SUBSCRIPTION_ID, Mms.EXPIRY), "${Mms.MESSAGE_TYPE} = $NOTICE", null, null)?.use { c ->
      if (!c.moveToFirst()) null
      else Waiting(c.getString(0).orEmpty(), c.getString(1).orEmpty(), if (c.isNull(2)) -1 else c.getInt(2), c.getLong(3).takeIf { it > 0 }?.let { it * 1000 })
    }

  /**
   * Puts the downloaded message in the place of its notice, with the id and date that already stand for it. It becomes a
   * message last, so one that was interrupted is downloaded again. Returns false if it was there already.
   */
  fun complete(id: Long, m: MmsContent): Boolean = synchronized(LOCK) {
    if (waiting(id) == null) return false
    val row = -id
    val oldFrom = resolver.query(uri(row, "addr"), arrayOf(Mms.Addr.ADDRESS), "${Mms.Addr.TYPE} = $FROM", null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    val from = m.from ?: oldFrom
    resolver.delete(uri(row, "part"), null, null)
    m.parts.forEachIndexed { i, p -> part(row, i, p) }
    resolver.delete(uri(row, "addr"), null, null)
    from?.let { address(row, it, FROM) }
    m.to.forEach { address(row, it, TO) }
    val people = mmsPeople(from, m.to, SimLines.ownNumbers(app)).address.split(", ")
    resolver.update(uri(row), ContentValues().apply {
      put(Mms.MESSAGE_TYPE, DOWNLOADED)
      put(Mms.THREAD_ID, thread(people))
      m.subject?.takeIf { !it.matches(NO_SUBJECT) }?.let {
        put(Mms.SUBJECT, String(it.toByteArray(), Charsets.ISO_8859_1)) // the bytes, one a letter: how Android keeps them
        put(Mms.SUBJECT_CHARSET, UTF_8)
      }
    }, null, null)
    details.remove(row)
    true
  }

  /** A message on its way out, with the id it has from now on. It is a draft, which nothing shows, until all of it is there. */
  fun keepOutgoing(address: String, parts: List<MmsPart>, subId: Int): Long {
    val row = ContentUris.parseId(resolver.insert(Mms.Draft.CONTENT_URI, ContentValues().apply {
      put(Mms.MESSAGE_TYPE, SENT)
      put(Mms.MMS_VERSION, VERSION)
      put(Mms.DATE, System.currentTimeMillis() / 1000)
      put(Mms.READ, 1)
      put(Mms.SEEN, 1)
      put(Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
      put(Mms.SUBSCRIPTION_ID, subId)
      put(Mms.THREAD_ID, thread(listOf(address)))
    })!!)
    try {
      address(row, "insert-address-token", FROM)
      address(row, address, TO)
      parts.forEachIndexed { i, p -> part(row, i, p) }
    } catch (e: Exception) {
      delete(-row)
      throw e
    }
    return -row
  }

  class Outgoing(val address: String, val subId: Int, val parts: List<MmsPart>)

  /** What is sent for the message with [id]. */
  fun outgoing(id: Long): Outgoing? {
    val m = byRow(-id) ?: return null
    val parts = resolver.query(uri(-id, "part"), arrayOf(Mms.Part._ID, Mms.Part.CONTENT_TYPE, Mms.Part.NAME, Mms.Part.TEXT), null, null, "${Mms.Part.SEQ} ASC")?.use { c ->
      List(c.count) {
        c.moveToNext()
        val text = c.getString(3)
        val data = if (text != null) ByteArray(0) else resolver.openInputStream(ContentUris.withAppendedId(PARTS, c.getLong(0)))!!.use { it.readBytes() }
        MmsPart(c.getString(1), c.getString(2), data, text)
      }
    }.orEmpty()
    return Outgoing(m.first, m.second, parts)
  }

  /** Who the message in [row] goes to, and through which SIM. */
  private fun byRow(row: Long): Pair<String, Int>? {
    val to = resolver.query(uri(row, "addr"), arrayOf(Mms.Addr.ADDRESS), "${Mms.Addr.TYPE} = $TO", null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
    val subId = resolver.query(uri(row), arrayOf(Mms.SUBSCRIPTION_ID), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else -1 } ?: return null
    return to to subId
  }

  /** On its way (from now on, so it is the newest of its conversation), sent or failed: one of Mms.MESSAGE_BOX_…. */
  fun setBox(id: Long, box: Int) {
    resolver.update(uri(-id), ContentValues().apply {
      put(Mms.MESSAGE_BOX, box)
      if (box == Mms.MESSAGE_BOX_OUTBOX) put(Mms.DATE, System.currentTimeMillis() / 1000)
    }, null, null)
  }

  private fun part(row: Long, index: Int, p: MmsPart) {
    val uri = resolver.insert(uri(row, "part"), ContentValues().apply {
      put(Mms.Part.SEQ, index)
      put(Mms.Part.CONTENT_TYPE, p.type)
      p.name?.let { put(Mms.Part.CONTENT_LOCATION, it); put(Mms.Part.CONTENT_ID, "<$it>"); put(Mms.Part.NAME, it) }
      if (p.text != null) {
        put(Mms.Part.CHARSET, UTF_8)
        put(Mms.Part.TEXT, p.text)
      }
    }) ?: error("Android didn't take a part")
    if (p.text == null) (resolver.openOutputStream(uri) ?: error("Android didn't take a part's file")).use { it.write(p.data) }
  }

  private fun address(row: Long, address: String, type: Int) {
    resolver.insert(uri(row, "addr"), ContentValues().apply {
      put(Mms.Addr.ADDRESS, address)
      put(Mms.Addr.CHARSET, UTF_8)
      put(Mms.Addr.TYPE, type)
    })
  }

  /** Android's own conversation, for other SMS apps: Coco makes its own by who a message is with. */
  private fun thread(people: List<String>): Long =
    runCatching { Threads.getOrCreateThreadId(app, people.toSet().ifEmpty { setOf("Unknown sender") }) }.getOrDefault(0)

  fun setRead(ids: Collection<Long>, read: Boolean) {
    if (ids.isEmpty()) return
    resolver.update(Mms.CONTENT_URI, ContentValues().apply {
      put(Mms.READ, if (read) 1 else 0)
      if (read) put(Mms.SEEN, 1)
    }, "${Mms._ID} IN (${ids.joinToString(",") { "${-it}" }})", null)
  }

  fun delete(id: Long) {
    resolver.delete(uri(-id), null, null)
    details.remove(-id)
  }

  /** Null when the phone doesn't let us (Xiaomi withholds READ_SMS even from the SMS app) or has no MMS. */
  private fun <T> read(block: () -> T): T? = try {
    block()
  } catch (e: Exception) {
    Log.w("MmsStore", "Couldn't read MMS", e)
    null
  }

  private fun uri(row: Long, of: String? = null): Uri =
    ContentUris.withAppendedId(Mms.CONTENT_URI, row).let { if (of == null) it else Uri.withAppendedPath(it, of) }

  private fun subject(kept: String, charset: Int): String? {
    val text = if (charset == UTF_8 && kept.all { it.code < 256 }) String(kept.toByteArray(Charsets.ISO_8859_1)) else kept
    return text.trim().takeIf { it.isNotEmpty() && !it.matches(NO_SUBJECT) }
  }

  private companion object {
    val LOCK = Any()
    val PARTS: Uri = Uri.parse("content://mms/part")
    /** What some phones write when there is none. */
    val NO_SUBJECT = Regex("(?i)<?no ?subject>?")
    // X-Mms-Message-Type
    const val SENT = 128
    const val NOTICE = 130
    const val DOWNLOADED = 132
    /** 1.2 */
    const val VERSION = 18
    // The header each address stood in
    const val CC = 130
    const val FROM = 137
    const val TO = 151
    const val UTF_8 = 106

    /** By row. Reading them takes one query a message, so they are kept. */
    val details = ConcurrentHashMap<Long, Detail>()
  }
}

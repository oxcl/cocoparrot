package app.coco.messenger.data

import android.content.Context
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What a [Change] changes. */
enum class Field { Read, Starred, Pinned, Archived, Spam, Trashed, Draft, Send }

/**
 * Something the person did that the server hasn't heard yet. [line] is the server's phone line, or [PHONE]: then only the
 * fact that [field] changed is kept, and what it is now is read from the phone when it is sent. [value]: "true" or
 * "false"; for Read a time, up to which it is read, or "false"; for Draft and Send the text. [id] is a sent text's own.
 */
data class Change(
  val seq: Long,
  val line: Int,
  val key: String,
  val address: String,
  val field: Field,
  val value: String,
  val at: Long,
  val id: String = "",
)

/** The "line" of this phone's own SMS, for a phone without an account (the server counts its lines from 1). */
const val PHONE = 0

/** What the person made of one conversation. [archivedAt]: the newest SMS from them when it was archived; a newer one brings it back. */
data class Marks(val starred: Boolean = false, val pinnedAt: Long? = null, val archivedAt: Long? = null)

/** An SMS in Spam or Trash; it stays in the phone's SMS database. [date] tells it from a later SMS that got the same row id. */
data class HiddenSms(val id: Long, val date: Long, val spam: Boolean, val trashed: Boolean)

data class PhoneDraft(val key: String, val address: String, val body: String, val updatedAt: Long)

/**
 * What the person did with this phone's conversations and Android's SMS database has no place for: stars, pins, archive,
 * spam, trash and drafts, and what the server still has to hear of it ([changes]). With an account this follows what is
 * done with the phone's own lines, so that nothing is missing when the account goes. It is the only copy, not a cache.
 * Blocking: call from a worker thread.
 */
class PhoneState(private val db: SqlDb) {
  private val _changes = MutableStateFlow(readChanges())

  /** What waits to be sent, oldest first. */
  val changes: StateFlow<List<Change>> = _changes.asStateFlow()

  // ---------- Conversations ----------

  fun marks(): Map<String, Marks> = db.query("SELECT key, starred, pinned_at, archived_at FROM conversation") {
    it.string(0)!! to Marks(it.long(1) == 1L, it.string(2)?.toLong(), it.string(3)?.toLong())
  }.toMap()

  fun marks(key: String): Marks = marks()[key] ?: Marks()

  fun setMarks(key: String, marks: Marks) {
    if (marks == Marks()) db.exec("DELETE FROM conversation WHERE key = ?", key)
    else db.exec(
      "INSERT OR REPLACE INTO conversation (key, starred, pinned_at, archived_at) VALUES (?, ?, ?, ?)",
      key, if (marks.starred) 1 else 0, marks.pinnedAt, marks.archivedAt,
    )
  }

  // ---------- Spam and trash ----------

  fun hidden(): Map<Long, HiddenSms> = readHidden("1 = 1")

  /** Those the server doesn't know are spam or trash. */
  fun untoldHidden(): Collection<HiddenSms> = readHidden("told = 0").values

  private fun readHidden(where: String) = db.query("SELECT sms, date, spam, trashed FROM hidden WHERE $where") {
    HiddenSms(it.long(0), it.long(1), it.long(2) == 1L, it.long(3) == 1L)
  }.associateBy { it.id }

  /** Moves [messages] in or out of Spam or Trash (null: as it was). [told]: the server hears of it another way. */
  fun hide(messages: List<SmsMessage>, spam: Boolean? = null, trashed: Boolean? = null, told: Boolean = false) = db.transaction {
    val before = hidden()
    for (m in messages) {
      val old = before[m.id]?.takeIf { it.date == m.date }
      val isSpam = spam ?: (old?.spam == true)
      val isTrashed = trashed ?: (old?.trashed == true)
      if (!isSpam && !isTrashed) forget(m.id)
      else db.exec(
        "INSERT OR REPLACE INTO hidden (sms, date, spam, trashed, told) VALUES (?, ?, ?, ?, ?)",
        m.id, m.date, if (isSpam) 1 else 0, if (isTrashed) 1 else 0, if (told) 1 else 0,
      )
    }
  }

  fun told(ids: Collection<Long>) = db.transaction { ids.forEach { db.exec("UPDATE hidden SET told = 1 WHERE sms = ?", it) } }

  /** The SMS is gone from the phone. */
  fun forget(id: Long) = db.exec("DELETE FROM hidden WHERE sms = ?", id)

  // ---------- Drafts ----------

  fun drafts(): List<PhoneDraft> = db.query("SELECT key, address, body, updated_at FROM draft ORDER BY updated_at DESC") {
    PhoneDraft(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.long(3))
  }

  fun draft(key: String): PhoneDraft? = drafts().firstOrNull { it.key == key }

  /** An empty [body] removes it. */
  fun setDraft(key: String, address: String, body: String, at: Long) {
    if (body.isBlank()) db.exec("DELETE FROM draft WHERE key = ?", key)
    else db.exec("INSERT OR REPLACE INTO draft (key, address, body, updated_at) VALUES (?, ?, ?, ?)", key, address, body, at)
  }

  // ---------- What the server hasn't heard ----------

  /** Queues a change. It takes the place of an earlier one of the same thing; each text to send ([id]) is its own. */
  fun changed(line: Int, key: String, address: String, field: Field, value: String, at: Long, id: String = "") {
    db.exec(
      "INSERT OR REPLACE INTO change (line, key, address, field, value, at, id) VALUES (?, ?, ?, ?, ?, ?, ?)",
      line, key, address, field.name, value, at, id,
    )
    _changes.value = readChanges()
  }

  /** The server has it (or refused it). One made again meanwhile has another number and stays. */
  fun done(change: Change) {
    db.exec("DELETE FROM change WHERE seq = ?", change.seq)
    _changes.value = readChanges()
  }

  private fun readChanges() = db.query("SELECT seq, line, key, address, field, value, at, id FROM change ORDER BY seq") {
    Change(it.long(0), it.long(1).toInt(), it.string(2)!!, it.string(3)!!, Field.valueOf(it.string(4)!!), it.string(5)!!, it.long(6), it.string(7)!!)
  }

  // ---------- Accounts ----------

  fun isEmpty(): Boolean = _changes.value.isEmpty() && marks().isEmpty() && hidden().isEmpty() && drafts().isEmpty()

  /** From now on this belongs to no account: the next one that signs in gets all of it, and nothing meant for the last one's lines. */
  fun release() = db.transaction {
    db.exec("DELETE FROM change")
    db.exec("UPDATE hidden SET told = 0")
    for ((key, m) in marks()) {
      if (m.starred) changed(PHONE, key, key, Field.Starred, "", 0)
      if (m.pinnedAt != null) changed(PHONE, key, key, Field.Pinned, "", 0)
      if (m.archivedAt != null) changed(PHONE, key, key, Field.Archived, "", 0)
    }
    for (d in drafts()) changed(PHONE, d.key, d.address, Field.Draft, "", d.updatedAt)
    _changes.value = readChanges()
  }

  /** Forgets everything except what is in Spam or Trash, which would otherwise come back into the inbox. */
  fun clear() = db.transaction {
    listOf("change", "conversation", "draft").forEach { db.exec("DELETE FROM $it") }
    db.exec("UPDATE hidden SET told = 0")
    _changes.value = emptyList()
  }

  companion object {
    /** A new version needs its `upgrades` in [get]: this is never started over. */
    private const val VERSION = 1

    val SCHEMA = listOf(
      "CREATE TABLE conversation(key TEXT PRIMARY KEY, starred INTEGER NOT NULL, pinned_at INTEGER, archived_at INTEGER)",
      "CREATE TABLE hidden(sms INTEGER PRIMARY KEY, date INTEGER NOT NULL, spam INTEGER NOT NULL, trashed INTEGER NOT NULL, told INTEGER NOT NULL)",
      "CREATE TABLE draft(key TEXT PRIMARY KEY, address TEXT NOT NULL, body TEXT NOT NULL, updated_at INTEGER NOT NULL)",
      """CREATE TABLE change(
        seq INTEGER PRIMARY KEY AUTOINCREMENT, line INTEGER NOT NULL, key TEXT NOT NULL, address TEXT NOT NULL,
        field TEXT NOT NULL, value TEXT NOT NULL, at INTEGER NOT NULL, id TEXT NOT NULL,
        UNIQUE(line, key, field, id))""",
    )

    @Volatile private var instance: PhoneState? = null

    fun get(context: Context): PhoneState = instance ?: synchronized(this) {
      instance ?: PhoneState(AndroidSqlDb(context, "phone-state.db", VERSION, SCHEMA, upgrades = emptyMap())).also { instance = it }
    }
  }
}

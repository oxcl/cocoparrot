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

/**
 * An SMS in Spam or Trash; it stays in the phone's SMS database. [date] tells it from a later SMS that got the same row id. [trashedAt]:
 * since when it is in the trash, which is emptied after a while (sms/Trash.kt).
 */
data class HiddenSms(val id: Long, val date: Long, val spam: Boolean, val trashed: Boolean, val trashedAt: Long? = null)

/**
 * How the person wants one conversation to be on this phone: its colour (an accent's name), what is behind it, until when it makes no
 * sound ([ALWAYS]) and the SIM card answers go from. Null: as every other.
 */
data class ChatLook(val color: String? = null, val background: String? = null, val mutedUntil: Long? = null, val sim: Int? = null) {
  fun isMuted(now: Long = System.currentTimeMillis()) = mutedUntil != null && mutedUntil > now

  companion object {
    const val ALWAYS = Long.MAX_VALUE
  }
}

/** What goes to Spam by itself: texts of a number ([key] as in its conversation, [name] as it was written) or, a [word], with it in them. */
data class Blocked(val key: String, val name: String, val word: Boolean)

/** To be reminded [at] a time of one message, which its conversation and its [date] tell. [line] as in [Change]. */
data class Reminder(val key: String, val date: Long, val line: Int, val address: String, val body: String, val at: Long)

data class PhoneDraft(val key: String, val address: String, val body: String, val updatedAt: Long)

/**
 * A text to be sent at [at] by this phone. [line] as in [Change]: [PHONE] with the SIM [subId] for one of this phone, else the server's
 * line of another phone. [pictures] are files of ours. [failed]: its time came and it couldn't be sent.
 */
data class ScheduledText(
  val id: Long,
  val line: Int,
  val subId: Int,
  val address: String,
  val body: String,
  val pictures: List<String>,
  val at: Long,
  val failed: Boolean = false,
)

/**
 * What the person did with this phone's conversations and Android's SMS database has no place for: stars, pins, archive,
 * spam, trash, who is no spammer, how a chat looks and sounds, what is blocked, reminders, drafts and what is to be sent later, and what the server still has to hear of it ([changes]). With an account this follows what is
 * done with the phone's own lines, so that nothing is missing when the account goes. It is the only copy, not a cache.
 * Blocking: call from a worker thread.
 */
class PhoneState(private val db: SqlDb) {
  private val _changes = MutableStateFlow(readChanges())
  private val _scheduled = MutableStateFlow(readScheduled())
  private val _looks = MutableStateFlow(readLooks())
  private val _blocked = MutableStateFlow(readBlocked())
  private val _reminders = MutableStateFlow(readReminders())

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

  private fun readHidden(where: String) = db.query("SELECT sms, date, spam, trashed, trashed_at FROM hidden WHERE $where") {
    HiddenSms(it.long(0), it.long(1), it.long(2) == 1L, it.long(3) == 1L, it.string(4)?.toLong())
  }.associateBy { it.id }

  /** Moves [messages] in or out of Spam or Trash (null: as it was). [told]: the server hears of it another way. */
  fun hide(messages: List<SmsMessage>, spam: Boolean? = null, trashed: Boolean? = null, told: Boolean = false, now: Long = System.currentTimeMillis()) = db.transaction {
    val before = hidden()
    for (m in messages) {
      val old = before[m.id]?.takeIf { it.date == m.date }
      val isSpam = spam ?: (old?.spam == true)
      val isTrashed = trashed ?: (old?.trashed == true)
      if (!isSpam && !isTrashed) forget(m.id)
      else db.exec(
        "INSERT OR REPLACE INTO hidden (sms, date, spam, trashed, told, trashed_at) VALUES (?, ?, ?, ?, ?, ?)",
        m.id, m.date, if (isSpam) 1 else 0, if (isTrashed) 1 else 0, if (told) 1 else 0, if (isTrashed) old?.trashedAt ?: now else null,
      )
    }
  }

  fun told(ids: Collection<Long>) = db.transaction { ids.forEach { db.exec("UPDATE hidden SET told = 1 WHERE sms = ?", it) } }

  /** The SMS is gone from the phone. */
  fun forget(id: Long) = db.exec("DELETE FROM hidden WHERE sms = ?", id)

  /** Whether the person said that texts of [key] aren't spam. */
  fun trusts(key: String): Boolean = db.query("SELECT 1 FROM trusted WHERE key = ?", key) { it.long(0) }.isNotEmpty()

  fun trust(key: String, on: Boolean) = db.exec(if (on) "INSERT OR IGNORE INTO trusted (key) VALUES (?)" else "DELETE FROM trusted WHERE key = ?", key)

  // ---------- How a chat looks and sounds ----------

  /** Of the conversations that aren't as every other, by their key. */
  val looks: StateFlow<Map<String, ChatLook>> = _looks.asStateFlow()

  @Synchronized
  fun setLook(key: String, change: (ChatLook) -> ChatLook) {
    val look = change(_looks.value[key] ?: ChatLook())
    if (look == ChatLook()) db.exec("DELETE FROM look WHERE key = ?", key)
    else db.exec("INSERT OR REPLACE INTO look (key, color, background, muted_until, sim) VALUES (?, ?, ?, ?, ?)", key, look.color, look.background, look.mutedUntil, look.sim)
    _looks.value = readLooks()
  }

  private fun readLooks() = db.query("SELECT key, color, background, muted_until, sim FROM look") {
    it.string(0)!! to ChatLook(it.string(1), it.string(2), it.string(3)?.toLong(), it.string(4)?.toInt())
  }.toMap()

  // ---------- Blocked numbers and words ----------

  val blocked: StateFlow<List<Blocked>> = _blocked.asStateFlow()

  fun block(b: Blocked) = changeBlocked { db.exec("INSERT OR REPLACE INTO blocked (key, word, name) VALUES (?, ?, ?)", b.key, if (b.word) 1 else 0, b.name) }

  fun unblock(key: String, word: Boolean = false) = changeBlocked { db.exec("DELETE FROM blocked WHERE key = ? AND word = ?", key, if (word) 1 else 0) }

  @Synchronized
  private fun changeBlocked(change: () -> Unit) {
    change()
    _blocked.value = readBlocked()
  }

  private fun readBlocked() = db.query("SELECT key, name, word FROM blocked ORDER BY name COLLATE NOCASE") { Blocked(it.string(0)!!, it.string(1)!!, it.long(2) == 1L) }

  // ---------- Reminders ----------

  /** The soonest first. */
  val reminders: StateFlow<List<Reminder>> = _reminders.asStateFlow()

  fun remind(r: Reminder) = changeReminders {
    db.exec("INSERT OR REPLACE INTO reminder (key, date, line, address, body, at) VALUES (?, ?, ?, ?, ?, ?)", r.key, r.date, r.line, r.address, r.body, r.at)
  }

  fun forgetReminder(key: String, date: Long) = changeReminders { db.exec("DELETE FROM reminder WHERE key = ? AND date = ?", key, date) }

  @Synchronized
  private fun changeReminders(change: () -> Unit) {
    change()
    _reminders.value = readReminders()
  }

  private fun readReminders() = db.query("SELECT key, date, line, address, body, at FROM reminder ORDER BY at") {
    Reminder(it.string(0)!!, it.long(1), it.long(2).toInt(), it.string(3)!!, it.string(4)!!, it.long(5))
  }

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

  // ---------- To be sent later ----------

  /** The soonest first. */
  val scheduled: StateFlow<List<ScheduledText>> = _scheduled.asStateFlow()

  fun schedule(line: Int, subId: Int, address: String, body: String, pictures: List<String>, at: Long) = changeScheduled {
    db.exec("INSERT INTO scheduled (line, sub, address, body, pictures, at, failed) VALUES (?, ?, ?, ?, ?, ?, 0)", line, subId, address, body, pictures.joinToString("\n"), at)
  }

  fun reschedule(id: Long, body: String, at: Long) = changeScheduled { db.exec("UPDATE scheduled SET body = ?, at = ?, failed = 0 WHERE id = ?", body, at, id) }

  fun unschedule(id: Long) = changeScheduled { db.exec("DELETE FROM scheduled WHERE id = ?", id) }

  /** Takes one back before it goes out; false when it is on its way already. */
  fun takeBack(id: Long): Boolean {
    var there = false
    changeScheduled {
      there = readScheduled().any { it.id == id && !it.failed }
      if (there) db.exec("DELETE FROM scheduled WHERE id = ?", id)
    }
    return there
  }

  /**
   * Those to send [now]. They count as failed until they are taken out ([unschedule]), so that none goes out twice when the app is
   * stopped in the middle.
   */
  fun takeDue(now: Long): List<ScheduledText> {
    var due = emptyList<ScheduledText>()
    changeScheduled {
      due = readScheduled().filter { !it.failed && it.at <= now }
      due.forEach { db.exec("UPDATE scheduled SET failed = 1 WHERE id = ?", it.id) }
    }
    return due
  }

  @Synchronized
  private fun changeScheduled(change: () -> Unit) {
    db.transaction { change() }
    _scheduled.value = readScheduled()
  }

  private fun readScheduled() = db.query("SELECT id, line, sub, address, body, pictures, at, failed FROM scheduled ORDER BY at, id") {
    ScheduledText(
      it.long(0), it.long(1).toInt(), it.long(2).toInt(), it.string(3)!!, it.string(4)!!, it.string(5)!!.split('\n').filter(String::isNotEmpty), it.long(6), it.long(7) == 1L,
    )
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

  fun isEmpty(): Boolean = _changes.value.isEmpty() && marks().isEmpty() && hidden().isEmpty() && drafts().isEmpty() && scheduled.value.isEmpty() && looks.value.isEmpty() && blocked.value.isEmpty()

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
    db.exec("DELETE FROM scheduled WHERE line <> ?", PHONE)
    db.exec("DELETE FROM reminder WHERE line <> ?", PHONE)
    _changes.value = readChanges()
    _scheduled.value = readScheduled()
    _reminders.value = readReminders()
  }

  /** Forgets everything except what is in Spam or Trash, which would otherwise come back into the inbox. */
  fun clear() = db.transaction {
    listOf("change", "conversation", "draft", "scheduled", "trusted", "look", "blocked", "reminder").forEach { db.exec("DELETE FROM $it") }
    db.exec("UPDATE hidden SET told = 0")
    _changes.value = emptyList()
    _scheduled.value = emptyList()
    _looks.value = emptyMap()
    _blocked.value = emptyList()
    _reminders.value = emptyList()
  }

  companion object {
    /** A new version needs its `upgrades` in [get]: this is never started over. */
    private const val VERSION = 4

    private const val SCHEDULED = """CREATE TABLE scheduled(
      id INTEGER PRIMARY KEY AUTOINCREMENT, line INTEGER NOT NULL, sub INTEGER NOT NULL, address TEXT NOT NULL,
      body TEXT NOT NULL, pictures TEXT NOT NULL, at INTEGER NOT NULL, failed INTEGER NOT NULL)"""

    private const val TRUSTED = "CREATE TABLE trusted(key TEXT PRIMARY KEY)"

    private const val LOOK = "CREATE TABLE look(key TEXT PRIMARY KEY, color TEXT, background TEXT, muted_until INTEGER, sim INTEGER)"
    private const val BLOCKED = "CREATE TABLE blocked(key TEXT NOT NULL, word INTEGER NOT NULL, name TEXT NOT NULL, PRIMARY KEY(key, word))"
    private const val REMINDER = """CREATE TABLE reminder(
      key TEXT NOT NULL, date INTEGER NOT NULL, line INTEGER NOT NULL, address TEXT NOT NULL, body TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(key, date))"""

    val SCHEMA = listOf(
      "CREATE TABLE conversation(key TEXT PRIMARY KEY, starred INTEGER NOT NULL, pinned_at INTEGER, archived_at INTEGER)",
      "CREATE TABLE hidden(sms INTEGER PRIMARY KEY, date INTEGER NOT NULL, spam INTEGER NOT NULL, trashed INTEGER NOT NULL, told INTEGER NOT NULL, trashed_at INTEGER)",
      "CREATE TABLE draft(key TEXT PRIMARY KEY, address TEXT NOT NULL, body TEXT NOT NULL, updated_at INTEGER NOT NULL)",
      """CREATE TABLE change(
        seq INTEGER PRIMARY KEY AUTOINCREMENT, line INTEGER NOT NULL, key TEXT NOT NULL, address TEXT NOT NULL,
        field TEXT NOT NULL, value TEXT NOT NULL, at INTEGER NOT NULL, id TEXT NOT NULL,
        UNIQUE(line, key, field, id))""",
      SCHEDULED,
      TRUSTED,
      LOOK, BLOCKED, REMINDER,
    )

    internal val UPGRADES = mapOf(
      2 to listOf(SCHEDULED),
      3 to listOf(TRUSTED),
      // What is in the trash already has its 30 days from now on.
      4 to listOf(
        "ALTER TABLE hidden ADD COLUMN trashed_at INTEGER", "UPDATE hidden SET trashed_at = strftime('%s', 'now') * 1000 WHERE trashed = 1",
        LOOK, BLOCKED, REMINDER,
      ),
    )

    @Volatile private var instance: PhoneState? = null

    fun get(context: Context): PhoneState = instance ?: synchronized(this) {
      instance ?: PhoneState(AndroidSqlDb(context, "phone-state.db", VERSION, SCHEMA, upgrades = UPGRADES)).also { instance = it }
    }
  }
}

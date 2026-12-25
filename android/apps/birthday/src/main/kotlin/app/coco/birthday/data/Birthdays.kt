package app.coco.birthday.data

import app.coco.core.calendar.CalDate
import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import app.coco.core.store.SqlDb
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The people and when to be reminded of them, kept on this phone. Everything is written here first and works without an
 * account; [sync] brings it together with the server when there is one. [onChange]: something was changed here.
 */
class Birthdays(
  db: () -> SqlDb,
  private val kv: KeyValueStore,
  private val now: () -> Long = System::currentTimeMillis,
  private val today: () -> CalDate = { LocalDate.now().let { CalDate(it.year, it.monthValue, it.dayOfMonth) } },
  private val onChange: () -> Unit = {},
) {
  private val db by lazy(db)
  private val syncing = Mutex()

  private val _people = MutableStateFlow<List<PersonDto>?>(null)

  /** Everyone, each date as seen from today. Null until read from storage. */
  val people: StateFlow<List<PersonDto>?> = _people.asStateFlow()

  private val _times = MutableStateFlow(kv.getString(TIMES)?.let { runCatching { CocoJson.decodeFromString(ReminderTimes.serializer(), it) }.getOrNull() } ?: ReminderTimes())
  val times: StateFlow<ReminderTimes> = _times.asStateFlow()

  /** Reads the list again; also what moves the dates on when a day has passed. */
  suspend fun load() = withContext(Dispatchers.IO) { show() }

  private fun show() {
    val day = today()
    _people.value = db.query("SELECT json FROM people WHERE deleted = 0") { decode(it.string(0)!!) }.map { it.comingUp(day) }.sortedBy { it.name.lowercase() }
  }

  /** What is in the database changes, then the screen; then it is sent and Calendar is told. */
  private suspend fun change(write: () -> Unit) {
    withContext(Dispatchers.IO) {
      db.transaction(write)
      show()
    }
    onChange()
  }

  /** Always newer than what was there, also when this phone's clock is behind: that is what decides which change stays. */
  private fun put(p: PersonDto) {
    val id = p.id ?: UUID.randomUUID().toString()
    db.exec("INSERT OR IGNORE INTO people (id, json, updated_at, dirty) VALUES (?, '', 0, 1)", id)
    db.exec("UPDATE people SET json = ?, updated_at = MAX(?, updated_at + 1), dirty = 1, deleted = 0 WHERE id = ?", encode(p.copy(id = id)), now(), id)
  }

  suspend fun save(person: PersonDto) = change { put(person) }

  suspend fun setStarred(people: List<PersonDto>, starred: Boolean) = change { people.forEach { put(it.copy(starred = starred)) } }

  /** Gone for good; what the server had is remembered until it knows. */
  suspend fun delete(people: List<PersonDto>) = change {
    for (p in people) {
      db.exec("DELETE FROM people WHERE id = ? AND known = 0", p.id)
      db.exec("UPDATE people SET deleted = 1, dirty = 1, updated_at = MAX(?, updated_at + 1) WHERE id = ?", now(), p.id)
    }
  }

  /** Adds those whose contact isn't here yet. */
  suspend fun import(people: List<PersonDto>): ImportResult {
    val have = this.people.value.orEmpty().mapNotNull { it.contactKey }.toMutableSet()
    val new = people.filter { it.contactKey == null || have.add(it.contactKey) }
    if (new.isNotEmpty()) change { new.forEach(::put) }
    return ImportResult(new.size, people.size - new.size)
  }

  fun setTimes(times: ReminderTimes) {
    _times.value = times
    kv.putString(TIMES, CocoJson.encodeToString(ReminderTimes.serializer(), times))
    kv.putString(TIMES_CHANGED, "1")
    onChange()
  }

  /** True the first time it is called: whether to offer importing the phone's contacts. */
  fun takeImportOffer(): Boolean {
    if (kv.getString(IMPORT_OFFERED) != null) return false
    kv.putString(IMPORT_OFFERED, "1")
    return true
  }

  // ---------- With a server ----------

  /** Whose the data is, once it was synced: the account's name to say, and what tells accounts apart. */
  private var owner: Pair<String, String>?
    get() = kv.getString(OWNER)?.split('\n')?.let { it[0] to it[1] }
    set(value) = if (value == null) kv.remove(OWNER) else kv.putString(OWNER, "${value.first}\n${value.second}")

  /** The account whose people are on this phone, when it isn't [account]; the person says what happens to them first. */
  suspend fun belongsToAnother(account: String): String? = withContext(Dispatchers.IO) {
    owner?.takeIf { it.second != account && db.query("SELECT 1 FROM people WHERE deleted = 0 LIMIT 1") {}.isNotEmpty() }?.first
  }

  /** Whether something was changed here that the server hasn't heard of. */
  suspend fun unsent(): Boolean = withContext(Dispatchers.IO) { db.query("SELECT 1 FROM people WHERE dirty = 1 LIMIT 1") {}.isNotEmpty() }

  /** What is here goes on as nobody's: the next account gets it as new. */
  suspend fun detach() = withContext(Dispatchers.IO) {
    db.transaction {
      db.exec("DELETE FROM people WHERE deleted = 1")
      for (p in db.query("SELECT json FROM people") { decode(it.string(0)!!) }) {
        // Ids of its own: the old ones are the other account's.
        val id = UUID.randomUUID().toString()
        db.exec("UPDATE people SET id = ?, json = ?, dirty = 1, known = 0 WHERE id = ?", id, encode(p.copy(id = id)), p.id)
      }
    }
    owner = null
    show()
  }

  /** Removes everything from this phone. */
  suspend fun clear() = withContext(Dispatchers.IO) {
    db.exec("DELETE FROM people")
    for (key in listOf(OWNER, TIMES, TIMES_CHANGED)) kv.remove(key)
    _times.value = ReminderTimes()
    show()
  }

  /** Sends what changed here and takes what the server has. [account] tells accounts apart, [name] is for people. Throws when it can't be reached. */
  suspend fun sync(api: BirthdayApi, account: String, name: String) = syncing.withLock {
    withContext(Dispatchers.IO) {
      if (belongsToAnother(account) != null) return@withContext
      // Nothing was left of the other account's.
      if (owner?.second != account) db.exec("DELETE FROM people WHERE deleted = 1")
      do {
        val sent = db.query("SELECT id, json, updated_at, known, deleted FROM people WHERE dirty = 1 LIMIT $BATCH") {
          Change(it.string(0)!!, it.long(2), it.long(3) == 1L, it.long(4) == 1L, if (it.long(4) == 1L) null else decode(it.string(1)!!))
        }
        val changed = kv.getString(TIMES_CHANGED) != null
        val times = _times.value
        val answer = api.sync(SyncRequest(sent, SettingsDto(ZoneId.systemDefault().id, times.notifyHours.takeIf { changed }, times.daysBefore.takeIf { changed })))
        db.transaction {
          // Changed again meanwhile: that goes with the next round. The rest is as the server says.
          for (c in sent) db.exec("UPDATE people SET dirty = 0 WHERE id = ? AND updated_at = ?", c.id, c.updatedAt)
          val waiting = db.query("SELECT id FROM people WHERE dirty = 1") { it.string(0)!! }.toSet()
          db.exec("DELETE FROM people WHERE dirty = 0")
          for (p in answer.people) {
            if (p.id in waiting) db.exec("UPDATE people SET known = 1 WHERE id = ?", p.id)
            else db.exec("INSERT INTO people (id, json, updated_at, dirty, known) VALUES (?, ?, ?, 0, 1)", p.id, encode(p.person), p.updatedAt)
          }
        }
        owner = name to account
        if (_times.value == times) {
          _times.value = answer.settings
          kv.putString(TIMES, CocoJson.encodeToString(ReminderTimes.serializer(), answer.settings))
          kv.remove(TIMES_CHANGED)
        }
        show()
      } while (sent.size == BATCH)
    }
  }

  private fun encode(p: PersonDto) = CocoJson.encodeToString(PersonDto.serializer(), p)
  private fun decode(json: String) = CocoJson.decodeFromString(PersonDto.serializer(), json)

  private companion object {
    const val TIMES = "times"
    const val TIMES_CHANGED = "times-changed"
    const val OWNER = "owner"
    const val IMPORT_OFFERED = "import-offered"

    /** As many as the server takes at once. */
    const val BATCH = 100
  }
}

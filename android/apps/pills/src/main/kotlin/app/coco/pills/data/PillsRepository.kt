package app.coco.pills.data

import app.coco.core.network.CocoJson
import app.coco.core.store.SqlDb
import app.coco.pills.core.Dose
import app.coco.pills.core.Ledger
import app.coco.pills.core.MISSED
import app.coco.pills.core.Merge
import app.coco.pills.core.Pill
import app.coco.pills.core.SKIPPED
import app.coco.pills.core.Schedule
import app.coco.pills.core.STOCK_ADJUST
import app.coco.pills.core.STOCK_REFILL
import app.coco.pills.core.STOCK_START
import app.coco.pills.core.StockEntry
import app.coco.pills.core.TAKEN
import app.coco.pills.core.Timetable
import app.coco.pills.core.isSameAs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZoneId
import java.util.UUID

/** Everything the screens and the alarms read. */
data class Snapshot(
  val pills: List<Pill> = emptyList(),
  /** The recorded doses of each pill, by due time. */
  val doses: Map<String, Map<Long, Dose>> = emptyMap(),
  /** Every stock entry of each pill, deleted ones included (the ledger skips them). */
  val stock: Map<String, List<StockEntry>> = emptyMap(),
  /** The account this is synced with ([accountKey]); null: it belongs to nobody but this phone. */
  val owner: String? = null,
  /** What [owner] is called, as of the last sync. */
  val ownerName: String? = null,
) {
  fun pill(id: String) = pills.firstOrNull { it.id == id }
  fun records(pillId: String): Map<Long, Dose> = doses[pillId].orEmpty()

  /** Can be below 0; see [Ledger.shown]. */
  fun stock(pillId: String): Double = Ledger.stock(stock[pillId].orEmpty(), records(pillId).values)
}

/** What an answer to a dose did. */
enum class AnswerResult { OK, NO_SUCH_PILL, ARCHIVED, NOT_ON_SCHEDULE }

/** What has changed here and still has to reach the server. */
data class Dirty(val pills: List<PillChange>, val doses: List<Dose>, val stock: List<StockEntry>) {
  val size get() = pills.size + doses.size + stock.size
  val isEmpty get() = size == 0
}

sealed interface PillChange {
  val id: String
  val updatedAt: Long

  data class Upsert(val pill: Pill) : PillChange {
    override val id get() = pill.id
    override val updatedAt get() = pill.updatedAt
  }

  data class Delete(override val id: String, override val updatedAt: Long) : PillChange
}

/**
 * The phone's data: pills, doses, stock. Written to the local database first (so nothing depends on the network),
 * read from memory, and synced with the server by [SyncEngine]. The rules (docs/pills/API.md) are the server's too.
 * Thread-safe; calls are quick local database work.
 */
class PillsRepository(private val db: SqlDb, private val clock: () -> Long = System::currentTimeMillis) {
  private val lock = Any()
  private val _state = MutableStateFlow(Snapshot())
  val state: StateFlow<Snapshot> = _state.asStateFlow()

  init {
    reload()
  }

  private fun reload() = synchronized(lock) { _state.value = read() }

  private fun read(): Snapshot {
    val pills = db.query("SELECT json FROM pills WHERE deleted = 0 ORDER BY json") { CocoJson.decodeFromString(Pill.serializer(), it.string(0)!!) }
      .sortedBy { it.name.lowercase() }
    val doses = db.query("SELECT pill_id, due_at, status, at, amount, updated_at FROM doses") {
      Dose(it.string(0)!!, it.long(1), it.string(2)!!, it.long(3), it.string(4)!!.toDouble(), it.long(5))
    }.groupBy { it.pillId }.mapValues { (_, v) -> v.associateBy { it.dueAt } }
    val stock = db.query("SELECT id, pill_id, kind, delta, at, note, updated_at, deleted FROM stock") {
      StockEntry(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3)!!.toDouble(), it.long(4), it.string(5)!!, it.long(6), it.long(7) != 0L)
    }.groupBy { it.pillId }
    return Snapshot(pills, doses, stock, getKv(KEY_OWNER), getKv(KEY_OWNER_NAME))
  }

  // ---------- Writing rows ----------

  private fun putPill(p: Pill, dirty: Boolean) =
    db.exec(
      "INSERT OR REPLACE INTO pills (id, json, updated_at, deleted, dirty) VALUES (?, ?, ?, 0, ?)",
      p.id, CocoJson.encodeToString(Pill.serializer(), p), p.updatedAt, if (dirty) 1 else 0,
    )

  private fun putDose(d: Dose, dirty: Boolean) =
    db.exec(
      "INSERT OR REPLACE INTO doses (pill_id, due_at, status, at, amount, updated_at, dirty) VALUES (?, ?, ?, ?, ?, ?, ?)",
      d.pillId, d.dueAt, d.status, d.at, d.amount, d.updatedAt, if (dirty) 1 else 0,
    )

  private fun putStock(e: StockEntry, dirty: Boolean) =
    db.exec(
      "INSERT OR REPLACE INTO stock (id, pill_id, kind, delta, at, note, updated_at, deleted, dirty) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
      e.id, e.pillId, e.kind, e.delta, e.at, e.note, e.updatedAt, if (e.deleted) 1 else 0, if (dirty) 1 else 0,
    )

  private fun newStock(pillId: String, kind: String, delta: Double, at: Long) = StockEntry(UUID.randomUUID().toString(), pillId, kind, delta, at, "", at, false)

  // ---------- What the person does ----------

  /**
   * A new pill with the stock it starts with. [takeFirstNow]: the first dose is taken right now (an interval pill): it
   * is recorded as taken, so the next one is due an interval from now.
   */
  fun createPill(pill: Pill, startStock: Double, takeFirstNow: Boolean = false) = synchronized(lock) {
    val at = clock()
    val first = pill.schedule as? Schedule.Interval
    val taken = takeFirstNow && first != null
    var created = pill.copy(startAt = at, updatedAt = at)
    if (taken) {
      created = created.copy(schedule = first!!.copy(first = at))
      // A pill for a while whose last one is this one has nothing left to remind about.
      if (!created.isOngoing && startStock - created.doseAmount <= 0) created = created.copy(archivedAt = at)
    }
    db.transaction {
      putPill(created, true)
      if (startStock > 0) putStock(newStock(pill.id, STOCK_START, startStock, at), true)
      if (taken) putDose(Dose(pill.id, at, TAKEN, at, pill.doseAmount, at), true)
    }
    reload()
  }

  /**
   * Saves a changed pill. A new schedule starts the schedule afresh from now; doses that went unanswered under the old
   * one are written as missed first.
   */
  fun updatePill(pill: Pill, zone: ZoneId) = synchronized(lock) {
    val old = _state.value.pill(pill.id) ?: return@synchronized
    val at = clock()
    var startAt = old.startAt
    if (old.schedule != pill.schedule) {
      reconcileMissed(zone, at)
      startAt = at
    }
    putPill(pill.copy(startAt = startAt, archivedAt = old.archivedAt, updatedAt = at), true)
    reload()
  }

  fun setArchived(id: String, archived: Boolean) = synchronized(lock) {
    val p = _state.value.pill(id) ?: return@synchronized
    val at = clock()
    // Coming back from the archive starts the schedule afresh: nothing is owed for the time it was away.
    putPill(p.copy(archivedAt = if (archived) at else null, startAt = if (archived) p.startAt else at, updatedAt = at), true)
    reload()
  }

  /** Deletes a pill with its doses and stock, on every device. */
  fun deletePill(id: String) = synchronized(lock) {
    val p = _state.value.pill(id) ?: return@synchronized
    val at = clock()
    db.transaction {
      db.exec("INSERT OR REPLACE INTO pills (id, json, updated_at, deleted, dirty) VALUES (?, ?, ?, 1, 1)", id, CocoJson.encodeToString(Pill.serializer(), p), at)
      purge(id)
    }
    reload()
  }

  private fun purge(pillId: String) {
    db.exec("DELETE FROM doses WHERE pill_id = ?", pillId)
    db.exec("DELETE FROM stock WHERE pill_id = ?", pillId)
    db.exec("DELETE FROM kv WHERE key = ?", "low:$pillId")
  }

  /**
   * Taken or skipped for the dose due at [dueAt] (also a missed one, late). A temporary pill whose stock runs out with
   * this dose is archived.
   */
  fun answer(pillId: String, dueAt: Long, status: String, zone: ZoneId, at: Long = clock()): AnswerResult = synchronized(lock) {
    require(status == TAKEN || status == SKIPPED)
    val snap = _state.value
    val pill = snap.pill(pillId) ?: return AnswerResult.NO_SUCH_PILL
    if (!pill.isActive) return AnswerResult.ARCHIVED
    if (Timetable.occurrences(pill, snap.records(pillId), zone, at, dueAt, dueAt).none { it.dueAt == dueAt }) return AnswerResult.NOT_ON_SCHEDULE
    val dose = Dose(pillId, dueAt, status, at, if (status == TAKEN) pill.doseAmount else 0.0, at)
    db.transaction {
      putDose(dose, true)
      if (status == TAKEN && !pill.isOngoing) {
        val left = Ledger.stock(snap.stock[pillId].orEmpty(), snap.records(pillId).values.filter { it.dueAt != dueAt } + dose)
        if (left <= 0) putPill(pill.copy(archivedAt = at, updatedAt = at), true)
      }
    }
    reload()
    AnswerResult.OK
  }

  /** "I bought [amount]" (refill) or "I counted [amount]" (adjust: the stock is now this). */
  fun addStock(pillId: String, kind: String, amount: Double) = synchronized(lock) {
    require(kind == STOCK_REFILL || kind == STOCK_ADJUST)
    val snap = _state.value
    if (snap.pill(pillId) == null) return@synchronized
    val delta = if (kind == STOCK_ADJUST) amount - snap.stock(pillId) else amount
    putStock(newStock(pillId, kind, delta, clock()), true)
    reload()
  }

  /** Takes back a mistaken entry. */
  fun removeStock(entryId: String) = synchronized(lock) {
    val e = _state.value.stock.values.flatten().firstOrNull { it.id == entryId } ?: return@synchronized
    putStock(e.copy(deleted = true, updatedAt = clock()), true)
    reload()
  }

  /** Writes the `missed` record of every dose whose window has passed unanswered. Returns how many. */
  fun reconcileMissed(zone: ZoneId, at: Long = clock()): Int = synchronized(lock) {
    val snap = _state.value
    val missed = ArrayList<Dose>()
    for (p in snap.pills.filter { it.isActive }) {
      val recent = maxOf(p.startAt, at - RECENT_MS)
      val occ = Timetable.occurrences(p, snap.records(p.id), zone, at, recent, at)
      for (dueAt in Timetable.missedWithoutRecord(occ)) {
        missed.add(Dose(p.id, dueAt, MISSED, at, 0.0, at))
      }
    }
    if (missed.isEmpty()) return 0
    db.transaction { missed.forEach { putDose(it, true) } }
    reload()
    missed.size
  }

  // ---------- Sync ----------

  fun dirty(limit: Int): Dirty = synchronized(lock) {
    val pills = db.query("SELECT json, updated_at, deleted, id FROM pills WHERE dirty = 1 LIMIT $limit") {
      if (it.long(2) != 0L) PillChange.Delete(it.string(3)!!, it.long(1)) else PillChange.Upsert(CocoJson.decodeFromString(Pill.serializer(), it.string(0)!!))
    }
    val doses = db.query("SELECT pill_id, due_at, status, at, amount, updated_at FROM doses WHERE dirty = 1 LIMIT ${limit - pills.size}") {
      Dose(it.string(0)!!, it.long(1), it.string(2)!!, it.long(3), it.string(4)!!.toDouble(), it.long(5))
    }
    val stock = db.query("SELECT id, pill_id, kind, delta, at, note, updated_at, deleted FROM stock WHERE dirty = 1 LIMIT ${limit - pills.size - doses.size}") {
      StockEntry(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3)!!.toDouble(), it.long(4), it.string(5)!!, it.long(6), it.long(7) != 0L)
    }
    Dirty(pills, doses, stock)
  }

  /** What the server answered: [sent] is clean now (unless changed again meanwhile), [remote] merged in, [cursor] kept. */
  fun applySync(sent: Dirty, remote: Remote, cursor: Long) = synchronized(lock) {
    db.transaction {
      for (c in sent.pills) db.exec("UPDATE pills SET dirty = 0 WHERE id = ? AND updated_at = ?", c.id, c.updatedAt)
      db.exec("DELETE FROM pills WHERE deleted = 1 AND dirty = 0")
      for (d in sent.doses) db.exec("UPDATE doses SET dirty = 0 WHERE pill_id = ? AND due_at = ? AND updated_at = ?", d.pillId, d.dueAt, d.updatedAt)
      for (e in sent.stock) db.exec("UPDATE stock SET dirty = 0 WHERE id = ? AND updated_at = ?", e.id, e.updatedAt)

      merge(remote)
      setKv(KEY_CURSOR, cursor.toString())
    }
    reload()
  }

  /**
   * What is here becomes [owner]'s, who has [remote] on the server so far ([cursor]). Everything here goes up with the next
   * sync; what the server knows already is settled as in every sync. A pill entered both here and there becomes one.
   */
  fun adopt(owner: String, remote: Remote, cursor: Long) = synchronized(lock) {
    db.transaction {
      listOf("pills", "doses", "stock").forEach { db.exec("UPDATE $it SET dirty = 1") }
      merge(remote)
      joinTwins(known = remote.pills.mapTo(HashSet()) { it.id })
      setKv(KEY_CURSOR, cursor.toString())
      setKv(KEY_OWNER, owner)
    }
    reload()
  }

  /** The account this is synced with is called [name]. */
  fun nameOwner(name: String) = synchronized(lock) {
    if (_state.value.ownerName == name) return@synchronized
    setKv(KEY_OWNER_NAME, name)
    reload()
  }

  /**
   * Pills only this phone has that are the same as one the server [known]s: two would ring for one dose. The server's stays,
   * with its stock (it is the same box); what was answered here moves to it.
   */
  private fun joinTwins(known: Set<String>) {
    val snap = read()
    val at = clock()
    val (theirs, mine) = snap.pills.filter { it.isActive }.partition { it.id in known }
    // More than one of here can be the same: each finds what the one before left.
    val records = theirs.associate { it.id to snap.records(it.id).toMutableMap() }
    for (p in mine) {
      val twin = theirs.firstOrNull { it.isSameAs(p) } ?: continue
      val there = records.getValue(twin.id)
      var taken = 0.0
      for (d in snap.records(p.id).values.filter { it.status != MISSED }) {
        val before = there[d.dueAt]
        val moved = d.copy(pillId = twin.id)
        if (Merge.dose(before, moved) !== moved) continue
        putDose(moved, true)
        there[d.dueAt] = moved
        taken += moved.amount - (before?.amount ?: 0.0)
      }
      if (taken != 0.0) putStock(newStock(twin.id, STOCK_ADJUST, taken, at), true)
      db.exec("DELETE FROM pills WHERE id = ?", p.id)
      purge(p.id)
    }
  }

  /** Takes in what the server sent. */
  private fun merge(remote: Remote) {
    val snap = _state.value
    for (c in remote.pills) when (c) {
      is PillChange.Delete -> {
        val local = db.query("SELECT updated_at FROM pills WHERE id = ?", c.id) { it.long(0) }.firstOrNull()
        if (local == null || c.updatedAt >= local) {
          db.exec("DELETE FROM pills WHERE id = ?", c.id)
          purge(c.id)
        }
      }
      is PillChange.Upsert -> {
        val local = db.query("SELECT updated_at FROM pills WHERE id = ?", c.id) { it.long(0) }.firstOrNull()
        if (local == null || c.updatedAt >= local) putPill(c.pill, false)
      }
    }
    for (d in remote.doses) {
      if (db.query("SELECT 1 FROM pills WHERE id = ? AND deleted = 0", d.pillId) { 1 }.isEmpty()) continue
      val local = snap.records(d.pillId)[d.dueAt]
      if (Merge.dose(local, d) === d) putDose(d, false)
    }
    for (e in remote.stock) {
      if (db.query("SELECT 1 FROM pills WHERE id = ? AND deleted = 0", e.pillId) { 1 }.isEmpty()) continue
      val local = snap.stock[e.pillId].orEmpty().firstOrNull { it.id == e.id }
      if (Merge.stock(local, e) === e) putStock(e, false)
    }
  }

  /** The server's revision this phone has everything up to. */
  var cursor: Long
    get() = getKv(KEY_CURSOR)?.toLongOrNull() ?: 0L
    set(value) = setKv(KEY_CURSOR, value.toString())

  /** What is here belongs to nobody but this phone from now on; the next account to sign in gets it as new. */
  fun release() = synchronized(lock) {
    db.exec("DELETE FROM kv WHERE key IN (?, ?, ?)", KEY_OWNER, KEY_OWNER_NAME, KEY_CURSOR)
    reload()
  }

  /** Nothing stays on this phone. Only when the person said so: it may be the only copy. */
  fun clear() = synchronized(lock) {
    db.transaction { listOf("pills", "doses", "stock", "kv").forEach { db.exec("DELETE FROM $it") } }
    reload()
  }

  // ---------- Low-stock notices (this phone only) ----------

  /** When the low-stock notice of a pill was last shown; null = not showing. */
  fun lowNoticeAt(pillId: String): Long? = getKv("low:$pillId")?.toLongOrNull()

  fun setLowNoticeAt(pillId: String, at: Long?) = if (at == null) synchronized(lock) { db.exec("DELETE FROM kv WHERE key = ?", "low:$pillId") } else setKv("low:$pillId", at.toString())

  private fun getKv(key: String): String? = synchronized(lock) { db.query("SELECT value FROM kv WHERE key = ?", key) { it.string(0) }.firstOrNull() }

  private fun setKv(key: String, value: String) = synchronized(lock) { db.exec("INSERT OR REPLACE INTO kv (key, value) VALUES (?, ?)", key, value) }

  /** What the server sent. */
  data class Remote(val pills: List<PillChange>, val doses: List<Dose>, val stock: List<StockEntry>) {
    operator fun plus(next: Remote) = Remote(pills + next.pills, doses + next.doses, stock + next.stock)
  }

  companion object {
    private const val KEY_CURSOR = "cursor"
    private const val KEY_OWNER = "owner"
    private const val KEY_OWNER_NAME = "ownerName"

    /** Calendar pills only need the recent past to work out what is due. */
    const val RECENT_MS = 35 * 86_400_000L
  }
}

package app.coco.calendar.data

import app.coco.calendar.core.Agenda
import app.coco.calendar.core.Alert
import app.coco.calendar.core.CalendarSettings
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventAlerts
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.EventChanges
import app.coco.calendar.core.EventMark
import app.coco.calendar.core.MarkIcon
import app.coco.calendar.core.Scope
import app.coco.calendar.core.SeriesEdit
import app.coco.calendar.core.Snapshot
import app.coco.calendar.core.WeekStart
import app.coco.calendar.core.alertsKey
import app.coco.calendar.core.alertsProblem
import app.coco.calendar.core.calendarNameProblem
import app.coco.calendar.core.markKey
import app.coco.calendar.ics.IcsImport
import app.coco.calendar.ics.IcsPlan
import app.coco.calendar.ics.IcsWrite
import app.coco.calendar.ics.ParsedIcs
import app.coco.core.alarm.AlarmStyle
import app.coco.core.calendar.Zones
import app.coco.core.network.CocoJson
import app.coco.core.store.SqlDb
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

/** Saved, or why not (a sentence for the person). */
sealed interface Saved {
  /** [event] is the row that now holds the change; null after a deletion. */
  data class Done(val event: Event? = null) : Saved
  data class Refused(val reason: String) : Saved
}

/** An account: [key] tells it from those of every server, [name] is what the person calls it. */
data class Owner(val key: String, val name: String)

/**
 * The phone's calendars, events and alerts. Written to the local database first (so nothing depends on the network or an
 * account), read from memory ([state]; [agenda] for what is when), and with an account synced by [SyncEngine]. The rules
 * (docs/calendar/API.md) are the server's too. Thread-safe; everything that touches the database leaves the caller's thread.
 */
class CalendarRepository(
  private val db: SqlDb,
  private val clock: () -> Long = System::currentTimeMillis,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {
  private val lock = Any()
  private val _state = MutableStateFlow(Snapshot())
  val state: StateFlow<Snapshot> = _state.asStateFlow()

  private val _rejected = MutableStateFlow<List<Rejected>>(emptyList())

  /** Changes the server refused (its version is back on this phone), to tell the person; kept until [clearRejected]. */
  val rejected: StateFlow<List<Rejected>> = _rejected.asStateFlow()

  private val _owner = MutableStateFlow<Owner?>(null)

  /** The account the data belongs to ([claim]); null while it is nobody's, and until it has been read. */
  val owner: StateFlow<Owner?> = _owner.asStateFlow()

  /** Counts up when the phone is emptied, so an answer to the account before is not stored. */
  private var session = 0

  /** Under the lock, on a worker thread, with the data read. */
  private suspend fun <T> work(block: () -> T): T = withContext(Dispatchers.IO) {
    synchronized(lock) {
      if (!_state.value.loaded) read()
      block()
    }
  }

  /** Reads the database if that hasn't happened yet. Everything below does it too. */
  suspend fun load() = work {}

  private fun read() {
    val since = HashMap<String, Long>()
    fun <T> all(rows: Rows<T>): List<T> = db.query("SELECT json, id, alerts_since FROM ${rows.table} WHERE deleted = 0") {
      if (it.long(2) != 0L) since[it.string(1)!!] = it.long(2)
      rows.decode(it.string(0)!!)
    }
    val calendars = all(Rows.Calendars)
    val events = all(Rows.Events)
    val alerts = all(Rows.Alerts)
    val marks = all(Rows.Marks)
    val settings = getKv(KEY_SETTINGS)?.let { CocoJson.decodeFromString(CalendarSettings.serializer(), it) }
    _owner.value = getKv(KEY_OWNER)?.let { Owner(it.substringBefore('\n'), it.substringAfter('\n')) }
    _rejected.value = getKv(KEY_REJECTED)?.let { CocoJson.decodeFromString(ListSerializer(Rejected.serializer()), it) }.orEmpty()
    _state.value = Snapshot(true, sorted(calendars), events.associateBy { it.id }, alerts.associateBy { it.key }, marks.associateBy { it.key }, settings ?: CalendarSettings(), since)
  }

  /** The calendar that a phone without any starts with, so that it works without an account. */
  suspend fun begin() = work {
    if (_state.value.calendars.none { it.isOwn } && _owner.value == null && getKv(KEY_CURSOR) == null) edit { makeFirst() }
  }

  private fun sorted(calendars: Collection<EventCalendar>) = calendars.sortedWith(compareBy({ it.kind }, { it.position }, { it.name.lowercase() }, { it.id }))

  // ---------- What happens when ----------

  private val agendaLock = Mutex()
  private var agenda: Agenda? = null
  private val zone = MutableStateFlow(ZoneId.systemDefault().id)

  /** What happens when, on this phone's clock, as of now. Kept until something changes. */
  suspend fun agenda(): Agenda {
    load()
    return agendaOf(_state.value, ZoneId.systemDefault().id.also { zone.value = it })
  }

  /** [agenda], again after every change. */
  val agendas: Flow<Agenda> = combine(state.filter { it.loaded }, zone) { s, z -> s to z }.conflate().map { (s, z) -> agendaOf(s, z) }

  private suspend fun agendaOf(snapshot: Snapshot, zone: String): Agenda = withContext(Dispatchers.Default) {
    agendaLock.withLock { agenda?.takeIf { it.snapshot === snapshot && it.zone == zone } ?: Agenda(snapshot, zone).also { agenda = it } }
  }

  // ---------- Writing rows ----------

  /** Collects what one transaction changes, so the new state is made from the old one instead of reading everything again. */
  private inner class Edit {
    val old = _state.value
    val calendars = old.calendars.associateByTo(LinkedHashMap()) { it.id }
    val events = HashMap(old.events)
    val alerts = HashMap(old.ownAlerts)
    val marks = HashMap(old.marks)
    val since = HashMap(old.alertsSince)
    var settings = old.settings

    fun makeFirst() {
      setKv(KEY_LOCAL, "1")
      put(FIRST.copy(id = newId(), updatedAt = stamp(null)), true)
    }

    /** Later than the row before it, also when another device's clock is ahead: this change is the newest. */
    fun stamp(before: Long?) = maxOf(clock(), (before ?: 0) + 1)

    private fun <T> write(rows: Rows<T>, row: T, dirty: Boolean, alertsSince: Long?) {
      val id = rows.id(row)
      if (alertsSince != null) since[id] = alertsSince
      db.exec(
        "INSERT OR REPLACE INTO ${rows.table} (id, json, updated_at, alerts_since, deleted, dirty) VALUES (?, ?, ?, ?, 0, ?)",
        id, rows.encode(row), rows.updatedAt(row), since[id] ?: 0L, if (dirty) 1 else 0,
      )
    }

    fun put(c: EventCalendar, dirty: Boolean) {
      val before = calendars[c.id]
      // A calendar that is new on this phone starts silent: what its events reminded of until now is over.
      val since = when {
        before == null -> clock()
        c.visible && !before.visible || c.alerts != before.alerts || c.allDayAlerts != before.allDayAlerts -> c.updatedAt
        else -> null
      }
      write(Rows.Calendars, c, dirty, since)
      calendars[c.id] = c
    }

    fun put(e: Event, dirty: Boolean) {
      val before = events[e.id]
      // Changed here, a time that brings an alert into the past is known to the person; changed elsewhere, it may be news.
      val since = if (before != null && (e.alerts != before.alerts || dirty && e.time != before.time)) e.updatedAt else null
      if (since != null) this.since[e.id] = since
      db.exec(
        "INSERT OR REPLACE INTO events (id, calendar_id, series_id, json, updated_at, alerts_since, deleted, dirty) VALUES (?, ?, ?, ?, ?, ?, 0, ?)",
        e.id, e.calendarId, e.seriesId, Rows.Events.encode(e), e.updatedAt, this.since[e.id] ?: 0L, if (dirty) 1 else 0,
      )
      events[e.id] = e
    }

    fun put(a: EventAlerts, dirty: Boolean) {
      write(Rows.Alerts, a, dirty, if (a.alerts != alerts[a.key]?.alerts) a.updatedAt else null)
      alerts[a.key] = a
    }

    fun put(m: EventMark, dirty: Boolean) {
      db.exec("INSERT OR REPLACE INTO event_marks (id, json, updated_at, dirty) VALUES (?, ?, ?, ?)", m.key, Rows.Marks.encode(m), m.updatedAt, if (dirty) 1 else 0)
      marks[m.key] = m
    }

    /** Deleted here: a tombstone stays until the server has it. */
    fun bury(table: String, id: String, updatedAt: Long) {
      db.exec("UPDATE $table SET deleted = 1, dirty = 1, updated_at = ? WHERE id = ?", updatedAt, id)
      forget(id)
    }

    /** Deleted elsewhere. */
    fun remove(table: String, id: String) {
      db.exec("DELETE FROM $table WHERE id = ?", id)
      forget(id)
    }

    private fun forget(id: String) {
      calendars.remove(id)
      events.remove(id)
      alerts.remove(id)
      since.remove(id)
    }

    /** What belongs to a calendar goes with it, on the server too. */
    fun emptyCalendar(id: String) {
      db.exec("DELETE FROM events WHERE calendar_id = ?", id)
      events.values.removeAll { (it.calendarId == id).also { gone -> if (gone) since.remove(it.id) } }
      alerts.keys.filter { it.startsWith("$id:") }.forEach { remove(Rows.Alerts.table, it) }
    }

    fun store(settings: CalendarSettings) {
      this.settings = settings
      setKv(KEY_SETTINGS, CocoJson.encodeToString(CalendarSettings.serializer(), settings))
    }

    fun store(changes: EventChanges): Event? {
      for (id in changes.delete) bury(Rows.Events.table, id, stamp(old.event(id)?.updatedAt))
      var stored: Event? = null
      for (e in changes.put) {
        val new = e.copy(updatedAt = stamp(old.event(e.id)?.updatedAt))
        put(new, true)
        if (e.id == changes.event?.id) stored = new
      }
      return stored
    }

    fun snapshot() = Snapshot(true, sorted(calendars.values), events, alerts, marks, settings, since)
  }

  private fun <T> edit(changesState: Boolean = true, block: Edit.() -> T): T {
    val edit = Edit()
    val result = db.transaction { edit.block() }
    if (changesState) _state.value = edit.snapshot()
    return result
  }

  // ---------- Events ----------

  /** A new event in one of our own calendars, with how it looks in the month if that was chosen; `id`, `uid` and `createdAt` are filled in. */
  suspend fun createEvent(event: Event, mark: EventMark? = null): Saved = work {
    val id = event.id.ifEmpty(newId)
    val new = event.copy(id = id, uid = event.uid.ifEmpty { id }, seriesId = null, originalStart = null, createdAt = clock())
    refusal(new) ?: Saved.Done(edit {
      if (mark != null) put(mark.copy(key = id, updatedAt = stamp(null)), true)
      store(EventChanges(listOf(new), emptyList(), new))
    })
  }

  /**
   * Puts an .ics file's events into the own calendars ([IcsImport]), new ones into [calendarId] (the default one when it is
   * null or gone). Null when there is no own calendar.
   */
  suspend fun importIcs(file: ParsedIcs, calendarId: String?): IcsPlan? = work {
    val snap = _state.value
    val own = snap.calendars.filter { it.isOwn }
    val target = own.firstOrNull { it.id == calendarId } ?: snap.defaultCalendar ?: return@work null
    val ids = own.mapTo(HashSet()) { it.id }
    val plan = IcsImport(file, snap.events.values.filter { it.calendarId in ids }, target, snap.calendars.mapNotNull { it.accountEmail }, clock(), newId).plan()
    if (plan.put.isNotEmpty() || plan.remove.isNotEmpty()) edit { store(EventChanges(plan.put, plan.remove.map { it.id })) }
    plan
  }

  /** An event as an .ics file: the whole series, with its replaced occurrences, when it is part of one. */
  fun icsOf(id: String): String? {
    val events = _state.value.events
    val event = events[id] ?: return null
    val series = event.seriesId?.let(events::get) ?: event
    return IcsWrite.write(listOf(series) + events.values.filter { it.seriesId == series.id && it.originalStart != null }.sortedBy { it.originalStart }, clock())
  }

  /**
   * Saves [edited]. For a repeating event ([id] is the series or one of its replacing rows, see `Occurrence.eventId`),
   * [occurrence] says which one was being edited (`Occurrence.start`), [edited] has that occurrence's times, and [scope]
   * says what the change is for. Both are ignored for a single event. Moving a series to another calendar takes
   * [Scope.FOLLOWING] or [Scope.ALL]. [opened] is what the person started editing from: only what differs from it in
   * [edited] is saved over what is stored now, so what a sync brought meanwhile stays. Without it, [edited] is all theirs.
   */
  suspend fun updateEvent(id: String, edited: Event, scope: Scope = Scope.ALL, occurrence: String? = null, opened: Event? = null): Saved = work {
    val target = target(id, occurrence) ?: return@work GONE
    val event = target.event
    refusal(event)?.let { return@work it }
    val wanted = if (opened == null) edited else onto(stored(target), opened, edited)
    // The rule is the series': of a repeating one the row of this occurrence is what is done.
    refusal(wanted.copy(id = event.id, doneAt = wanted.doneAt.takeIf { wanted.rrule == null }))?.let { return@work it }
    val changes = if (!event.repeats) {
      val new = wanted.copy(id = event.id, uid = event.uid, seriesId = null, originalStart = null, createdAt = event.createdAt, doneAt = wanted.doneAt.takeIf { wanted.rrule == null })
      EventChanges(listOf(new), emptyList(), new)
    } else {
      SeriesEdit.update(event, target.rows, wanted, scope, target.occurrence, clock(), newId) ?: return@work GONE
    }
    Saved.Done(edit {
      // The rest of a series that was split looks as before.
      val rest = changes.put.firstOrNull { it.seriesId == null && it.id != event.id }
      if (rest != null) marks[event.id]?.let { put(it.copy(key = rest.id, updatedAt = stamp(null)), true) }
      store(changes)
    })
  }

  /** Marks a reminder as done, or as to be done again; of a repeating one the [occurrence] (`Occurrence.start`). */
  suspend fun setDone(id: String, occurrence: String?, done: Boolean): Saved = work {
    val target = target(id, occurrence) ?: return@work GONE
    if (!_state.value.canEdit(target.event)) return@work READ_ONLY
    if (!target.event.isReminder) return@work Saved.Refused("This is not a reminder")
    val wanted = stored(target).copy(doneAt = if (done) clock() else null)
    val changes = if (!target.event.repeats) EventChanges(listOf(wanted), emptyList(), wanted)
    else SeriesEdit.update(target.event, target.rows, wanted, Scope.THIS, target.occurrence, clock(), newId) ?: return@work GONE
    Saved.Done(edit { store(changes) })
  }

  /** [target] as the editor would open it now (`Draft.of`). */
  private fun stored(target: Target): Event {
    val event = target.event
    if (!event.repeats) return event
    target.rows.firstOrNull { it.originalStart == target.occurrence }?.let { return it.copy(rrule = event.rrule) }
    return event.copy(start = target.occurrence, end = endAfter(target.occurrence, length(event), event.allDay))
  }

  /**
   * What the person did to [opened] to get [edited], done to [now]. Start and length count separately, so a new end does
   * not bring back an old start; switching all day, on either side, makes the times one thing.
   */
  private fun onto(now: Event, opened: Event, edited: Event): Event {
    fun <T> pick(field: (Event) -> T): T = field(if (field(edited) != field(opened)) edited else now)
    val timesTouched = edited.allDay != opened.allDay || edited.start != opened.start || edited.end != opened.end
    val times = when {
      !timesTouched -> now
      edited.allDay != opened.allDay || now.allDay != opened.allDay -> edited
      else -> pick { it.start }.let { start ->
        now.copy(start = start, end = endAfter(start, length(if (length(edited) != length(opened)) edited else now), now.allDay))
      }
    }
    return now.copy(
      allDay = times.allDay, start = times.start, end = times.end, calendarId = pick { it.calendarId }, title = pick { it.title },
      location = pick { it.location }, notes = pick { it.notes }, url = pick { it.url }, timeZone = pick { it.timeZone },
      color = pick { it.color }, rrule = pick { it.rrule }, alerts = pick { it.alerts }, status = pick { it.status },
      busy = pick { it.busy }, organizer = pick { it.organizer }, attendees = pick { it.attendees }, response = pick { it.response }, doneAt = pick { it.doneAt },
    )
  }

  private fun length(e: Event) = Zones.wallMinutes(e.end) - Zones.wallMinutes(e.start)

  private fun endAfter(start: String, length: Long, allDay: Boolean): String {
    val end = Zones.wallMinutes(start) + length
    return if (allDay) Zones.isoDay(end / 1440) else Zones.wallText(end)
  }

  /** Deletes an event, or the part of a repeating one that [scope] and [occurrence] say. */
  suspend fun deleteEvent(id: String, scope: Scope = Scope.ALL, occurrence: String? = null): Saved = work {
    val target = target(id, occurrence) ?: return@work GONE
    if (!_state.value.canEdit(target.event)) return@work READ_ONLY
    val changes = if (!target.event.repeats) EventChanges(emptyList(), listOf(target.event.id))
    else SeriesEdit.delete(target.event, target.rows, scope, target.occurrence) ?: return@work GONE
    edit { store(changes) }
    Saved.Done()
  }

  private class Target(val event: Event, val rows: List<Event>, val occurrence: String)

  /** The event or series behind [id] (a replacing row stands for its occurrence). Without an occurrence it is the first. */
  private fun target(id: String, occurrence: String?): Target? {
    val snap = _state.value
    val row = snap.event(id) ?: return null
    if (!snap.isReplacing(row)) return Target(row, if (row.repeats) rowsOf(row) else emptyList(), occurrence ?: row.start)
    val series = snap.event(row.seriesId!!) ?: return null
    return Target(series, rowsOf(series), row.originalStart ?: return null)
  }

  private fun rowsOf(series: Event) = _state.value.replacing(series.id).filter { it.originalStart != null }

  /** Why an event can't be stored as it is. */
  private fun refusal(e: Event): Saved.Refused? = when {
    !_state.value.canEdit(e) -> READ_ONLY
    else -> e.problem()?.let(Saved::Refused)
  }

  /**
   * The user's own alerts for an external or birthday event, for its whole series; null takes them back. Our own events
   * keep theirs in the event ([updateEvent]).
   */
  suspend fun setOwnAlerts(event: Event, alerts: List<Alert>?): Saved = work {
    val snap = _state.value
    if (snap.canEdit(event)) return@work Saved.Refused("This event has its own alerts")
    alerts?.let(::alertsProblem)?.let { return@work Saved.Refused(it) }
    edit { put(EventAlerts(event.alertsKey, alerts, stamp(old.ownAlerts[event.alertsKey]?.updatedAt)), true) }
    Saved.Done(event)
  }

  /** How an event of any calendar looks in the month, for its whole series; [MarkIcon.NONE] takes it out. */
  suspend fun setMark(event: Event, icon: MarkIcon, label: String): Saved = work {
    val key = event.markKey
    edit { put(EventMark(key, icon, label.trim().take(EventMark.MAX_LABEL), stamp(old.marks[key]?.updatedAt)), true) }
    Saved.Done(event)
  }

  // ---------- Calendars ----------

  suspend fun createCalendar(name: String, color: String, alerts: List<Alert> = emptyList(), allDayAlerts: List<Alert> = emptyList()): EventCalendar = work {
    require(calendarNameProblem(name) == null) { "Not a calendar's name" }
    edit {
      val own = calendars.values.filter { it.isOwn }
      EventCalendar(
        id = newId(), name = name.trim(), color = color, alerts = alerts, allDayAlerts = allDayAlerts,
        isDefault = own.none { it.isDefault }, position = (own.maxOfOrNull { it.position } ?: -1) + 1, updatedAt = stamp(null),
      ).also { put(it, true) }
    }
  }

  /** Changes a calendar: name, colour, visible, the two lists of alerts; the position of an own one too. The rest stays. */
  suspend fun changeCalendar(id: String, change: (EventCalendar) -> EventCalendar): Saved = work {
    val old = _state.value.calendar(id) ?: return@work GONE
    val c = change(old)
    calendarNameProblem(c.name)?.let { return@work Saved.Refused(it) }
    (alertsProblem(c.alerts) ?: alertsProblem(c.allDayAlerts))?.let { return@work Saved.Refused(it) }
    val new = old.copy(
      name = c.name.trim(), color = c.color, visible = c.visible, alerts = c.alerts, allDayAlerts = c.allDayAlerts,
      position = if (old.isOwn) c.position else old.position,
    )
    if (new != old) edit { put(new.copy(updatedAt = stamp(old.updatedAt)), true) }
    Saved.Done()
  }

  /** New events go to this own calendar from now on. */
  suspend fun setDefaultCalendar(id: String): Saved = work {
    if (_state.value.calendar(id)?.isOwn != true) return@work READ_ONLY
    edit {
      calendars.values.filter { it.isOwn && it.isDefault != (it.id == id) }.forEach { put(it.copy(isDefault = it.id == id, updatedAt = stamp(it.updatedAt)), true) }
    }
    Saved.Done()
  }

  /** Deletes an own calendar with its events, on every device. */
  suspend fun deleteCalendar(id: String): Saved = work {
    val c = _state.value.calendar(id) ?: return@work GONE
    if (!c.isOwn) return@work READ_ONLY
    if (c.isDefault) return@work Saved.Refused("New events go to this calendar. Choose another for them first.")
    edit {
      emptyCalendar(id)
      bury(Rows.Calendars.table, id, stamp(c.updatedAt))
    }
    Saved.Done()
  }

  suspend fun setWeekStart(day: WeekStart) = work {
    edit {
      store(settings.copy(weekStart = day))
      setKv(KEY_SETTINGS_DIRTY, "1")
    }
  }

  // ---------- Accounts ----------

  /** Whether the data is [account]'s, or nobody's yet and so its from now on. False: another's, and nothing may be synced. */
  suspend fun claim(account: Owner): Boolean = work {
    if (_owner.value == null) {
      setKv(KEY_OWNER, "${account.key}\n${account.name}")
      _owner.value = account
    }
    _owner.value?.key == account.key
  }

  /** There is data that was made without an account: before any of it is sent, the server's has to be here ([join]). */
  suspend fun mustJoin(): Boolean = work { getKv(KEY_LOCAL) != null }

  /**
   * Everything the server has is here, next to what was made without an account. The calendar for new events is the
   * server's, and the phone's becomes one with it when they are the same to the person: equal names, or nothing in one of
   * them. Then all of ours can be sent.
   */
  suspend fun join() = work {
    edit {
      val theirs = theirCalendars()
      val own = calendars.values.filter { it.isOwn }
      val home = own.firstOrNull { it.isDefault && it.id in theirs }
      val ours = own.firstOrNull { it.isDefault && it.id !in theirs }
      val fresh = events.values.none { it.calendarId in theirs && calendars[it.calendarId]?.isOwn == true }
      if (home != null && ours != null) {
        val inOurs = events.values.filter { it.calendarId == ours.id }
        if (fresh || inOurs.isEmpty() || home.name.equals(ours.name, ignoreCase = true)) {
          val kept = if (!fresh) home else home.copy(name = ours.name, color = ours.color, visible = ours.visible, alerts = ours.alerts, allDayAlerts = ours.allDayAlerts)
          if (kept != home) put(kept.copy(updatedAt = stamp(home.updatedAt)), true)
          for (e in inOurs) {
            // They ring as before, also when the server's calendar has other alerts.
            val before = if (e.allDay) ours.allDayAlerts else ours.alerts
            val after = if (e.allDay) kept.allDayAlerts else kept.alerts
            put(e.copy(calendarId = home.id, alerts = e.alerts ?: before.takeIf { it != after }, updatedAt = stamp(e.updatedAt)), true)
          }
          remove(Rows.Calendars.table, ours.id)
        } else {
          put(ours.copy(isDefault = false, updatedAt = stamp(ours.updatedAt)), true)
        }
      }
      // The settings of an account in use count.
      if (!fresh) db.exec("DELETE FROM kv WHERE key = ?", KEY_SETTINGS_DIRTY)
      db.exec("DELETE FROM kv WHERE key IN ('$KEY_LOCAL', '$KEY_THEIRS')")
    }
  }

  private fun theirCalendars(): Set<String> = getKv(KEY_THEIRS)?.split(',')?.toSet().orEmpty()

  /**
   * The person signed out and keeps the data: from now on it is nobody's, and goes to the next account as new. What the
   * server reads elsewhere (Google, Outlook, birthdays, pills) can't be kept up to date here and goes.
   */
  suspend fun release() = work {
    session++
    edit {
      for (c in calendars.values.filter { !it.isOwn }) {
        db.exec("DELETE FROM events WHERE calendar_id = ?", c.id)
        events.values.removeAll { (it.calendarId == c.id).also { gone -> if (gone) since.remove(it.id) } }
        remove(Rows.Calendars.table, c.id)
      }
      for (rows in listOf(Rows.Calendars, Rows.Events, Rows.Alerts, Rows.Marks)) db.exec("UPDATE ${rows.table} SET dirty = 1")
      db.exec("DELETE FROM kv WHERE key IN ('$KEY_OWNER', '$KEY_CURSOR', '$KEY_THEIRS', '$KEY_REJECTED')")
      setKv(KEY_LOCAL, "1")
      if (calendars.values.none { it.isOwn }) makeFirst()
    }
    _owner.value = null
    _rejected.value = emptyList()
  }

  /** The person wants nothing of the account on this phone: it starts anew. */
  suspend fun clear() {
    work {
      session++
      db.transaction { listOf("calendars", "events", "event_alerts", "event_marks", "kv").forEach { db.exec("DELETE FROM $it") } }
      read()
    }
    begin()
  }

  // ---------- Sync ----------

  /** Something here has yet to be sent. */
  suspend fun hasUnsent(): Boolean = !dirty(1).isEmpty || weekStartToSend() != null

  suspend fun weekStartToSend(): WeekStart? = work { _state.value.settings.weekStart.takeIf { getKv(KEY_SETTINGS_DIRTY) != null } }

  /** The server has [day]; one chosen meanwhile is still to be sent. */
  suspend fun weekStartSent(day: WeekStart) = work {
    if (_state.value.settings.weekStart == day) db.exec("DELETE FROM kv WHERE key = ?", KEY_SETTINGS_DIRTY)
  }

  /** At most [limit] changes, in an order the server can take them: calendars, then events, series before what replaces them. */
  suspend fun dirty(limit: Int): Dirty = work {
    var left = limit
    fun <T> of(rows: Rows<T>, order: String): List<Change<T>> = db.query("SELECT id, updated_at, deleted, json FROM ${rows.table} WHERE dirty = 1 ORDER BY $order LIMIT $left") {
      if (it.long(2) != 0L) Change.Delete(it.string(0)!!, it.long(1)) else rows.put(rows.decode(it.string(3)!!))
    }.also { left -= it.size }
    Dirty(RowSet(of(Rows.Calendars, "updated_at"), of(Rows.Events, "series_id IS NOT NULL, updated_at"), of(Rows.Alerts, "updated_at"), of(Rows.Marks, "updated_at")), session)
  }

  /**
   * What the server answered to [sent]: those rows are clean now unless they changed again meanwhile. A clean row takes
   * whatever the server has (so also its version of a rejected one); a changed one keeps ours unless the server's is newer.
   */
  suspend fun applySync(sent: Dirty, remote: Remote) = work {
    if (sent.session != session) return@work
    // A choice that has yet to be sent counts more.
    val news = remote.settings?.takeIf { getKv(KEY_SETTINGS_DIRTY) == null }
    // Most syncs bring nothing: then nothing has to be computed again.
    edit(changesState = !remote.rows.isEmpty || news != null && news != _state.value.settings) {
      fun <T> sent(rows: Rows<T>, changes: List<Change<T>>) {
        for (c in changes) db.exec("UPDATE ${rows.table} SET dirty = 0 WHERE id = ? AND updated_at = ?", c.id, c.updatedAt)
        db.exec("DELETE FROM ${rows.table} WHERE deleted = 1 AND dirty = 0")
      }
      fun <T> received(rows: Rows<T>, changes: List<Change<T>>, put: (T) -> Unit, delete: (String) -> Unit) {
        for (c in changes) {
          val ours = db.query("SELECT updated_at FROM ${rows.table} WHERE id = ? AND dirty = 1", c.id) { it.long(0) }.firstOrNull()
          if (ours != null && ours > c.updatedAt) continue
          when (c) {
            is Change.Put -> put(c.row)
            is Change.Delete -> delete(c.id)
          }
        }
      }
      if (getKv(KEY_LOCAL) != null && remote.rows.calendars.isNotEmpty()) setKv(KEY_THEIRS, (theirCalendars() + remote.rows.calendars.map { it.id }).joinToString(","))
      sent(Rows.Calendars, sent.rows.calendars)
      sent(Rows.Events, sent.rows.events)
      sent(Rows.Alerts, sent.rows.alerts)
      sent(Rows.Marks, sent.rows.marks)
      received(Rows.Calendars, remote.rows.calendars, { put(it, false) }) {
        emptyCalendar(it)
        remove(Rows.Calendars.table, it)
      }
      received(Rows.Events, remote.rows.events, { put(it, false) }) { remove(Rows.Events.table, it) }
      received(Rows.Alerts, remote.rows.alerts, { put(it, false) }) { remove(Rows.Alerts.table, it) }
      // Taken back by a row without an icon, never deleted.
      received(Rows.Marks, remote.rows.marks, { put(it, false) }) {}
      news?.let(::store)
      setKv(KEY_CURSOR, remote.cursor.toString())
      // In the same transaction: the server's version replaces ours only together with the word that it did.
      if (remote.rejected.isNotEmpty()) setKv(KEY_REJECTED, CocoJson.encodeToString(ListSerializer(Rejected.serializer()), (_rejected.value + remote.rejected).distinct()))
    }
    if (remote.rejected.isNotEmpty()) _rejected.value = (_rejected.value + remote.rejected).distinct()
  }

  /** The person has read what was refused. */
  suspend fun clearRejected() = work {
    db.exec("DELETE FROM kv WHERE key = ?", KEY_REJECTED)
    _rejected.value = emptyList()
  }

  /** The server's revision this phone has everything up to. */
  suspend fun cursor(): Long = work { getKv(KEY_CURSOR)?.toLongOrNull() ?: 0L }

  private fun getKv(key: String): String? = db.query("SELECT value FROM kv WHERE key = ?", key) { it.string(0) }.firstOrNull()

  private fun setKv(key: String, value: String) = db.exec("INSERT OR REPLACE INTO kv (key, value) VALUES (?, ?)", key, value)

  private companion object {
    const val KEY_CURSOR = "cursor"
    const val KEY_SETTINGS = "settings"
    const val KEY_SETTINGS_DIRTY = "settingsDirty"
    const val KEY_REJECTED = "rejected"

    /** Whose the data is ([owner]). */
    const val KEY_OWNER = "owner"

    /** There while some of the data was made without an account and hasn't met the server's ([join]). */
    const val KEY_LOCAL = "local"

    /** The calendars the server sent since then. */
    const val KEY_THEIRS = "theirs"

    /** As the server makes a user's first one (`ensureUser`). */
    val FIRST = EventCalendar(
      id = "", name = "Calendar", color = "#d93025", isDefault = true,
      alerts = listOf(Alert(10, AlarmStyle.NOTIFICATION)), allDayAlerts = listOf(Alert(-540, AlarmStyle.NOTIFICATION)),
    )
    val GONE = Saved.Refused("This event is no longer there")
    val READ_ONLY = Saved.Refused("This calendar can only be read")
  }
}

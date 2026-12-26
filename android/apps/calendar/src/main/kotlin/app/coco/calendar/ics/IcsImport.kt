package app.coco.calendar.ics

import app.coco.calendar.core.Event
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.EventKind
import app.coco.calendar.core.EventStatus
import app.coco.core.calendar.Occurrences
import app.coco.core.calendar.Zones

/** What an import does: the rows to write and to remove, and [created] of them new. [notes] say what was left out. */
data class IcsPlan(val put: List<Event>, val remove: List<Event>, val created: Int, val notes: List<String>) {
  val updated get() = put.size - created
}

/**
 * Puts the events of a file into the person's own calendars: updates the ones that are there (same UID), adds the others
 * to [target], and removes what the file cancels. An event that is here in a newer version is left alone. Pure; the
 * repository stores the result. Does the same as the server's importEvents (workers/calendar ics.ts).
 *
 * [stored] are the events of the own calendars, [addresses] the person's own.
 */
class IcsImport(
  private val file: ParsedIcs,
  stored: Collection<Event>,
  private val target: EventCalendar,
  addresses: Collection<String>,
  private val now: Long,
  private val newId: () -> String,
) {
  private val addresses = addresses.map { it.lowercase() }.toSet()
  private val notes = LinkedHashSet(file.notes)
  private val before: Map<String, Event>

  /** The rows of each UID, as they will be. */
  private val byUid = HashMap<String, List<Event>>()
  private val written = LinkedHashSet<String>()
  private val removed = LinkedHashMap<String, Event>()

  init {
    val uids = file.events.mapTo(HashSet()) { it.uid }
    val rows = stored.filter { it.uid in uids }
    before = rows.associateBy { it.id }
    byUid += rows.groupBy { it.uid }
  }

  private fun rowsOf(uid: String) = byUid[uid].orEmpty()

  private fun put(e: Event) {
    e.problem()?.let {
      notes += "\"${e.title.take(60)}\" is left out: $it"
      return
    }
    byUid[e.uid] = rowsOf(e.uid).filter { it.id != e.id } + e
    written += e.id
  }

  private fun remove(e: Event) {
    byUid[e.uid] = rowsOf(e.uid).filter { it.id != e.id }
    written -= e.id
    before[e.id]?.let { removed[e.id] = it }
  }

  private fun goes(e: Event) = file.method == "CANCEL" || e.status == EventStatus.CANCELLED

  private fun isOlder(e: Event, known: Event?): Boolean {
    if (known == null || e.sequence >= known.sequence) return false
    notes += "\"${known.title.take(60)}\" is here in a newer version; it is left as it is"
    return true
  }

  /** The file's event as a row; what the person chose here (calendar, colour, alerts, answer) stays. */
  private fun merged(e: Event, known: Event?, chosen: Event? = known): Event {
    val self = addresses + known?.attendees.orEmpty().filter { it.self }.map { it.email.lowercase() }
    val attendees = e.attendees.map { if (it.email.lowercase() in self) it.copy(self = true) else it }
    // A file knows no reminders: one of ours stays one as long as the file has it as a moment.
    val reminder = known != null && known.isReminder && !e.allDay && e.end == e.start
    return e.copy(
      id = known?.id ?: newId(),
      calendarId = known?.calendarId ?: target.id,
      kind = if (reminder) EventKind.REMINDER else EventKind.EVENT,
      doneAt = if (reminder && known.start == e.start) known.doneAt else null,
      color = chosen?.color,
      alerts = if (chosen != null) chosen.alerts else e.alerts,
      attendees = attendees,
      response = known?.response ?: attendees.firstOrNull { it.self }?.status,
      createdAt = known?.createdAt ?: now,
      updatedAt = known?.updatedAt ?: now,
    )
  }

  private fun fits(series: Event, start: String) = series.repeats && Occurrences.isOccurrence(series.time, series.rrule, start)

  fun plan(): IcsPlan {
    // Whole events first: the ones that replace an occurrence need their series.
    val wholes = file.events.filter { it.originalStart == null }.associateBy { it.uid }
    for (e in wholes.values) {
      val known = rowsOf(e.uid).firstOrNull { it.originalStart == null }
      if (isOlder(e, known)) continue
      if (goes(e)) {
        rowsOf(e.uid).forEach(::remove)
        continue
      }
      val merged = merged(e, known)
      // Occurrences the person deleted here stay deleted.
      val next = merged.copy(exdates = (e.exdates + known?.exdates.orEmpty()).distinct().filter { fits(merged, it) }.sorted())
      put(next)
      for (r in rowsOf(e.uid)) {
        val start = r.originalStart ?: continue
        if (fits(next, start)) {
          // One that came alone before its series now belongs to it.
          if (r.seriesId != next.id) put(r.copy(seriesId = next.id, calendarId = next.calendarId))
        } else if (r.seriesId == next.id) remove(r)
      }
    }
    for (e in file.events) {
      val written = e.originalStart ?: continue
      val series = rowsOf(e.uid).firstOrNull { it.originalStart == null && it.repeats }
      val whole = wholes[e.uid]
      // The parser has the start in the zone of the file's series, else in the event's own.
      val start = if (series == null) written else startIn(series, written, (whole ?: e).timeZone)
      val ours = series?.takeIf { fits(it, start) }
      val known = rowsOf(e.uid).firstOrNull { it.originalStart == start }
      if (isOlder(e, known)) continue
      if (goes(e)) {
        if (known != null) remove(known)
        if (ours != null && start !in ours.exdates) put(ours.copy(exdates = (ours.exdates + start).sorted()))
        continue
      }
      // A file about this one time brings a deleted one back.
      if (whole == null && ours != null && start in ours.exdates) put(ours.copy(exdates = ours.exdates - start))
      // What was chosen for the series holds for a time that is told apart from it now.
      val row = merged(e, known, known ?: series.takeIf { whole == null })
      put(row.copy(originalStart = start, seriesId = ours?.id, calendarId = ours?.calendarId ?: row.calendarId))
    }
    val put = byUid.values.flatten().filter { it.id in written }
    return IcsPlan(put, removed.values.toList(), put.count { it.id !in before }, notes.toList())
  }

  private fun startIn(series: Event, start: String, timeZone: String) = when {
    series.allDay -> start.take(10)
    start.length == 10 -> start + series.start.drop(10)
    else -> Zones.toLocal(Zones.toEpoch(start, timeZone), series.timeZone)
  }
}

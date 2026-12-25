package app.coco.calendar.core

import app.coco.core.calendar.Zones

/** The event as the editor holds it: making one, taking an occurrence for editing, and keeping its times consistent. */
object Draft {
  /** A new one-hour event on [day] at [minute] after midnight, in the default calendar. */
  fun new(snapshot: Snapshot, day: Long, minute: Int, zone: String): Event {
    val start = day * 1440 + minute
    return Event(calendarId = snapshot.defaultCalendar?.id.orEmpty(), start = Zones.wallText(start), end = Zones.wallText(start + 60), timeZone = zone)
  }

  /** A new event as a reminder at its start, or back. */
  fun withKind(e: Event, kind: EventKind): Event = when {
    kind == e.kind -> e
    kind == EventKind.REMINDER -> withAllDay(e, false).let { it.copy(kind = kind, end = it.start, location = "", busy = false, alerts = Event.REMINDER_ALERTS) }
    else -> e.copy(kind = kind, end = Zones.wallText(Zones.wallMinutes(e.start) + 60), busy = true, alerts = null)
  }

  /** The occurrence as it is edited: its own times (in the event's form), and the series' rule. */
  fun of(o: Occurrence): Event {
    val series = o.series ?: return o.event
    if (o.event.id != series.id) return o.event.copy(rrule = series.rrule)
    val length = Zones.wallMinutes(series.end) - Zones.wallMinutes(series.start)
    val end = Zones.wallMinutes(o.start) + length
    return series.copy(start = o.start, end = if (series.allDay) Zones.isoDay(end / 1440) else Zones.wallText(end))
  }

  /** A new event of our own made from one occurrence: once, without the other people and whatever tied it to where it came from. */
  fun copy(o: Occurrence, calendarId: String): Event = of(o).copy(
    id = "", uid = "", calendarId = calendarId, rrule = null, exdates = emptyList(), seriesId = null, originalStart = null,
    attendees = emptyList(), organizer = null, response = null, link = null, person = null, alerts = o.event.alerts.takeIf { o.event.isReminder }, sequence = 0,
    status = EventStatus.CONFIRMED, doneAt = null, createdAt = 0, updatedAt = 0,
  )

  /** Moving the start moves the end; a reminder that is moved is to be done again. */
  fun withStart(e: Event, start: String): Event {
    val moved = Zones.wallMinutes(start) - Zones.wallMinutes(e.start)
    val end = Zones.wallMinutes(e.end) + moved
    return e.copy(start = start, end = if (e.allDay) Zones.isoDay(end / 1440) else Zones.wallText(end), doneAt = e.doneAt.takeIf { start == e.start })
  }

  fun withAllDay(e: Event, allDay: Boolean): Event {
    if (allDay == e.allDay) return e
    val first = Zones.dayOf(e.start)
    return if (allDay) {
      // An end at midnight belongs to the day before.
      val last = Math.floorDiv(maxOf(Zones.wallMinutes(e.end) - 1, Zones.wallMinutes(e.start)), 1440L)
      e.copy(allDay = true, start = Zones.isoDay(first), end = Zones.isoDay(last + 1))
    } else {
      val last = maxOf(first, Zones.dayOf(e.end) - 1)
      e.copy(allDay = false, start = Zones.wallText(first * 1440 + 9 * 60), end = Zones.wallText(last * 1440 + 10 * 60))
    }
  }
}

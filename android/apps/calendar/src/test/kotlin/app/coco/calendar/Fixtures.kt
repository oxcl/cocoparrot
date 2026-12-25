package app.coco.calendar

import app.coco.calendar.core.Agenda
import app.coco.calendar.core.CalendarKind
import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventKind
import app.coco.calendar.core.EventMark
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.Snapshot
import app.coco.calendar.data.RowSet
import app.coco.calendar.data.Rows
import app.coco.core.alarm.AlarmStyle
import app.coco.core.calendar.Zones

const val BERLIN = "Europe/Berlin"

fun at(local: String, zone: String = BERLIN) = Zones.toEpoch(local, zone)

val own = EventCalendar("own", "Calendar", isDefault = true, updatedAt = 1)
val google = EventCalendar("google", "Work", kind = CalendarKind.EXTERNAL, provider = "google", accountId = 7, position = 1, updatedAt = 1)
val birthdays = EventCalendar("birthdays", "Birthdays", kind = CalendarKind.BIRTHDAYS, position = 2, updatedAt = 1)

fun event(id: String, start: String, end: String = start, rrule: String? = null, calendarId: String = "own", uid: String = id) =
  Event(id = id, calendarId = calendarId, uid = uid, title = id, allDay = start.length == 10, start = start, end = end, timeZone = BERLIN, rrule = rrule, createdAt = 1, updatedAt = 1)

fun reminder(id: String, at: String, rrule: String? = null, style: AlarmStyle = AlarmStyle.NAG) =
  event(id, at, rrule = rrule).copy(kind = EventKind.REMINDER, busy = false, alerts = listOf(Alert(0, style)))

fun agenda(vararg events: Event, calendars: List<EventCalendar> = listOf(own, google, birthdays), zone: String = BERLIN, marks: List<EventMark> = emptyList()) =
  Agenda(Snapshot(true, calendars, events.associateBy { it.id }, marks = marks.associateBy { it.key }), zone)

fun rows(calendars: List<EventCalendar> = emptyList(), events: List<Event> = emptyList()) = RowSet(calendars.map(Rows.Calendars::put), events.map(Rows.Events::put))

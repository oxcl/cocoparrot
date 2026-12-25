package app.coco.calendar.core

import app.coco.calendar.agenda
import app.coco.calendar.at
import app.coco.calendar.event
import app.coco.core.alarm.AlarmStyle
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Freq
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Test

class EditingTest {
  @Test fun movingTheStartMovesTheEnd() {
    val e = event("e", "2026-12-07T10:00", "2026-12-07T11:30")
    assertEquals("2026-12-09T00:30", Draft.withStart(e, "2026-12-08T23:00").end)
    assertEquals("2026-12-13", Draft.withStart(event("d", "2026-12-07", "2026-12-09"), "2026-12-11").end)
  }

  @Test fun allDayAndBack() {
    val e = Draft.withAllDay(event("e", "2026-12-07T22:00", "2026-12-09T00:00"), true)
    assertEquals(listOf("2026-12-07", "2026-12-09"), listOf(e.start, e.end))
    val timed = Draft.withAllDay(e, false)
    assertEquals(listOf("2026-12-07T09:00", "2026-12-08T10:00"), listOf(timed.start, timed.end))
  }

  @Test fun anOccurrenceIsEditedWithItsOwnTimesAndTheSeriesRule() {
    val series = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;BYDAY=MO")
    val moved = event("r", "2026-12-22T15:00", "2026-12-22T16:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-21T10:00")
    val a = agenda(series, moved)
    val third = a.between(at("2026-12-14T00:00"), at("2026-12-15T00:00")).single()
    assertEquals(listOf("2026-12-14T10:00", "2026-12-14T11:00", "FREQ=WEEKLY;BYDAY=MO"), Draft.of(third).let { listOf(it.start, it.end, it.rrule) })
    val row = a.between(at("2026-12-22T00:00"), at("2026-12-23T00:00")).single()
    assertEquals(listOf("2026-12-22T15:00", "FREQ=WEEKLY;BYDAY=MO"), Draft.of(row).let { listOf(it.start, it.rrule) })
    val copy = Draft.copy(third, "other")
    assertEquals(listOf("", "other", null, "2026-12-14T10:00"), listOf(copy.id, copy.calendarId, copy.rrule, copy.start))
  }

  @Test fun theCustomEditorsRules() {
    val start = "2026-12-31T10:00" // Thursday, 10 Dey
    assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH", RepeatForm(Freq.WEEKLY, 2, weekdays = setOf(3, 0)).rrule(start))
    assertEquals("RSCALE=GREGORIAN;FREQ=MONTHLY;SKIP=BACKWARD;BYMONTHDAY=31", RepeatForm(Freq.MONTHLY).rrule(start))
    assertEquals("RSCALE=PERSIAN;FREQ=MONTHLY;BYMONTHDAY=10", RepeatForm(Freq.MONTHLY, calendar = Calendar.Jalali).rrule(start))
    assertEquals("FREQ=MONTHLY;COUNT=3;BYDAY=-1TH", RepeatForm(Freq.MONTHLY, dayMode = DayMode.LAST_WEEKDAY, count = 3).rrule(start))
    val until = RepeatForm(Freq.YEARLY, calendar = Calendar.Jalali, until = Zones.dayOf("2030-01-01")).rrule(start)
    assertEquals("RSCALE=PERSIAN;FREQ=YEARLY;UNTIL=20300101;BYMONTH=10;BYMONTHDAY=10", until)
    // Read back, it says the same.
    for (rule in listOf(until, "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH", "FREQ=MONTHLY;COUNT=3;BYDAY=-1TH", "FREQ=DAILY")) {
      assertEquals(Recurrence.parse(rule), Recurrence.parse(RepeatForm.of(rule, start).rrule(start)))
    }
  }

  @Test fun alertsInWords() {
    assertEquals("10 minutes before", AlertText.whenText(10, false, true))
    assertEquals("1 hour 30 min before", AlertText.whenText(90, false, true))
    assertEquals("At the time", AlertText.whenText(0, false, true))
    assertEquals("The same day at 09:00", AlertText.whenText(-540, true, true))
    assertEquals("1 day before at 18:00", AlertText.whenText(360, true, true))
    assertEquals("1 week before at 09:00 · Alarm", AlertText.of(Alert(AlertText.allDayBefore(7, 540), AlarmStyle.ALARM), true, true))
  }

  @Test fun searchFoldsPersianAndFindsThePeople() {
    val a = agenda(
      event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY").copy(title = "\u06A9\u0644\u0627\u0633 \u064A\u0648\u06AF\u0627"),
      event("p", "2026-12-08T10:00").copy(attendees = listOf(Attendee("Zoë", "z@example.com"))),
    )
    val now = at("2026-12-20T00:00")
    // Typed with the Persian yeh, stored with the Arabic one; the series gives its next time.
    assertEquals(listOf("2026-12-21T10:00"), EventSearch.search(a, "\u06CC\u0648\u06AF\u0627", now).map { it.start })
    assertEquals(listOf("p"), EventSearch.search(a, "zoe", now).map { it.event.id })
  }

  @Test fun aNewEventCanBeAReminderInstead() {
    val e = Event(calendarId = "own", title = "Stove", start = "2026-12-24T10:00", end = "2026-12-24T11:00", timeZone = "Europe/Berlin", location = "Home")
    val r = Draft.withKind(e, EventKind.REMINDER)
    assertEquals(null, r.problem())
    assertEquals(r.start, r.end)
    assertEquals(Event.REMINDER_ALERTS, r.alerts)
    assertEquals("2026-12-25T09:00", Draft.withStart(r, "2026-12-25T09:00").end)
    val back = Draft.withKind(r, EventKind.EVENT)
    assertEquals("2026-12-24T11:00" to null, back.end to back.alerts)
  }
}

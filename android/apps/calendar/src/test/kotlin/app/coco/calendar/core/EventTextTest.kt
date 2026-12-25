package app.coco.calendar.core

import app.coco.calendar.BERLIN
import app.coco.calendar.agenda
import app.coco.calendar.at
import app.coco.calendar.event
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EventTextTest {
  private fun one(e: Event) = agenda(e).between(0, Long.MAX_VALUE / 2).single()
  private fun text(e: Event, now: String, use24: Boolean = true) = EventText.reminder(one(e), at(now), BERLIN, use24)

  @Test fun saysHowSoon() {
    val e = event("e", "2026-12-24T15:00", "2026-12-24T16:00").copy(location = "Room 2")
    assertEquals("In 10 minutes · 15:00–16:00 · Room 2", EventText.reminder(one(e), at("2026-12-24T14:50") + 1500, BERLIN, true))
    assertEquals("In 1 minute · 3:00 PM–4:00 PM · Room 2", text(e, "2026-12-24T14:59", use24 = false))
    assertEquals("Now · 15:00–16:00 · Room 2", text(e, "2026-12-24T15:00"))
    assertEquals("Started 20 minutes ago · 15:00–16:00 · Room 2", text(e, "2026-12-24T15:20"))
    assertEquals("In 1 hour 30 min · 15:00–16:00 · Room 2", text(e, "2026-12-24T13:30"))
    assertEquals("Tomorrow · 15:00–16:00 · Room 2", text(e, "2026-12-23T15:00"))
    assertEquals("In 3 days · 24 December · 3 Dey · 15:00–16:00 · Room 2", text(e, "2026-12-21T15:00"))
  }

  @Test fun allDayEventsHaveBothDates() {
    assertEquals("Today · 24 December · 3 Dey", text(event("e", "2026-12-24", "2026-12-25"), "2026-12-24T09:00"))
    assertEquals("Tomorrow · 24–26 December · 3–5 Dey", text(event("e", "2026-12-24", "2026-12-27"), "2026-12-23T18:00"))
    assertEquals("30 December 2026 – 2 January 2027 · 9–12 Dey 1405", EventText.dates(Zones.dayOf("2026-12-30"), Zones.dayOf("2027-01-02"), year = true))
  }

  @Test fun timesOverMidnightAndWithoutLength() {
    assertEquals("23:00 – 25 December 01:00", EventText.times(one(event("e", "2026-12-24T23:00", "2026-12-25T01:00")), BERLIN, true))
    assertEquals("12:00 AM", EventText.times(one(event("e", "2026-12-24T00:00")), BERLIN, false))
  }

  @Test fun joinsMeetingsOnly() {
    fun of(url: String = "", location: String = "", notes: String = "") = MeetingLink.of(Event(url = url, location = location, notes = notes))
    assertEquals("https://us02web.zoom.us/j/1?pwd=a", of(notes = "Join: https://us02web.zoom.us/j/1?pwd=a."))
    assertEquals("https://meet.google.com/abc", of(url = "https://example.com", location = "https://meet.google.com/abc"))
    assertEquals("https://call.example.com/x", of(location = " https://call.example.com/x "))
    assertNull(of(url = "https://example.com/concert", notes = "see https://zoom.us.evil.example/j"))
    assertNull(of(location = "javascript:alert(1)", notes = "intent://zoom.us"))
  }

  @Test fun checksWhatTheServerWouldRefuse() {
    val ok = event("e", "2026-12-24T15:00", "2026-12-24T15:00")
    assertNull(ok.problem())
    assertNotNull(ok.copy(end = "2026-12-24T14:00").problem())
    assertNotNull(event("e", "2026-12-24", "2026-12-24").problem())
    assertNotNull(ok.copy(timeZone = "Mars/Olympus").problem())
    assertNotNull(ok.copy(rrule = "FREQ=DAILY;BYHOUR=3").problem())
    assertNotNull(ok.copy(alerts = List(11) { Alert(it) }).problem())
    assertNotNull(ok.copy(alerts = listOf(Alert(50_000))).problem())
    assertNotNull(ok.copy(start = "2026-13-24T15:00").problem())
    assertNotNull(ok.copy(url = "https://a.test/" + "x".repeat(2000)).problem())
    assertNotNull(ok.copy(rrule = "FREQ=DAILY", exdates = List(2001) { "2026-12-24T15:00" }).problem())
    assertNull(calendarNameProblem("n".repeat(100)))
    assertEquals("A calendar's name can have at most 100 characters", calendarNameProblem("n".repeat(101)))
    assertEquals("Give the calendar a name", calendarNameProblem("  "))
  }

  @Test fun anEndAtMidnightIsOnTheDayItNames() {
    val o = one(event("e", "2026-12-28T22:00", "2026-12-30T00:00"))
    assertEquals(Zones.dayOf("2026-12-30"), EventText.endDay(o.startAt, o.endAt, false, BERLIN))
    val allDay = one(event("d", "2026-12-24", "2026-12-28"))
    assertEquals(Zones.dayOf("2026-12-27"), EventText.endDay(allDay.startAt, allDay.endAt, true, BERLIN))
  }
}

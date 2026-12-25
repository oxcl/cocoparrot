package app.coco.calendar.core

import app.coco.calendar.agenda
import app.coco.calendar.at
import app.coco.calendar.birthdays
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaTest {
  private fun Agenda.list(from: String, to: String) = between(at(from, zone), at(to, zone))
  private fun List<Occurrence>.starts() = map { it.start }

  @Test fun aSeriesWithoutWhatIsGoneAndWithWhatWasMoved() {
    val a = agenda(
      event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;BYDAY=MO").copy(exdates = listOf("2026-12-14T10:00")),
      event("r", "2026-12-22T15:00", "2026-12-22T16:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-21T10:00", title = "moved"),
      event("c", "2026-12-28T10:00", "2026-12-28T11:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-28T10:00", status = EventStatus.CANCELLED),
    )
    val found = a.list("2026-12-01", "2027-01-05")
    assertEquals(listOf("2026-12-07T10:00", "2026-12-21T10:00", "2027-01-04T10:00"), found.starts())
    assertEquals(at("2026-12-22T15:00"), found[1].startAt)
    assertEquals("moved", found[1].title)
    assertEquals("s", found[1].eventId)
    // Moved out of a window it started in, into another.
    assertTrue(a.list("2026-12-21", "2026-12-22").isEmpty())
    assertEquals(1, a.list("2026-12-22", "2026-12-23").size)
  }

  @Test fun theSameEventIsShownOnceOursFirst() {
    val mine = event("mine", "2026-12-24T10:00", "2026-12-24T11:00", uid = "u")
    val copy = event("copy", "2026-12-24T09:00", "2026-12-24T10:00", calendarId = "google", uid = "u").copy(timeZone = "Europe/London")
    assertEquals(listOf("mine"), agenda(mine, copy).list("2026-12-24", "2026-12-25").map { it.event.id })
    // Hidden, ours doesn't stand in the way of the other.
    assertEquals(listOf("copy"), agenda(mine, copy, calendars = listOf(own.copy(visible = false), google)).list("2026-12-24", "2026-12-25").map { it.event.id })
    // Two accounts: the lower position.
    val other = copy.copy(id = "other", calendarId = "second")
    val calendars = listOf(google, google.copy(id = "second", position = 0))
    assertEquals(listOf("other"), agenda(copy, other, calendars = calendars).list("2026-12-24", "2026-12-25").map { it.event.id })
    // Another time of the same series is another occurrence.
    assertEquals(2, agenda(mine, copy.copy(start = "2026-12-24T12:00", end = "2026-12-24T13:00")).list("2026-12-24", "2026-12-25").size)
  }

  @Test fun externalOccurrencesAreNoReplacements() {
    val a = agenda(event("x", "2026-12-24T10:00", calendarId = "google", uid = "x").copy(seriesId = "google-series"))
    assertNull(a.list("2026-12-24", "2026-12-25").single().series)
  }

  @Test fun aTimeInAnotherZoneIsOnThisPhonesDay() {
    val ny = event("ny", "2026-12-24T20:00", "2026-12-24T21:00").copy(timeZone = "America/New_York")
    val days = agenda(ny).days(Zones.dayOf("2026-12-24")..Zones.dayOf("2026-12-26"))
    assertEquals(setOf(Zones.dayOf("2026-12-25")), days.keys)
    // An all-day event has no zone: the same date everywhere.
    val holiday = event("h", "2026-12-25", "2026-12-27")
    for (zone in listOf("America/Los_Angeles", "Asia/Tehran", "Pacific/Kiritimati")) {
      val o = agenda(holiday, zone = zone).list("2026-12-25", "2026-12-26").single()
      assertEquals("2026-12-25" to "2026-12-26", Zones.isoDay(o.firstDay) to Zones.isoDay(o.lastDay))
    }
  }

  @Test fun aSeriesKeepsItsWallClockWhenTheClockChanges() {
    val a = agenda(event("s", "2026-10-24T09:00", "2026-10-24T10:00", "FREQ=DAILY"))
    assertEquals(listOf(at("2026-10-24T09:00"), at("2026-10-25T09:00")), a.list("2026-10-24", "2026-10-26").map { it.startAt })
    assertEquals(25 * 3_600_000L, at("2026-10-25T09:00") - at("2026-10-24T09:00"))
  }

  @Test fun birthdaysSayTheAgeInTheirOwnCalendar() {
    // 1 Farvardin 1370, every year: Nowruz 1405 is 2026-03-21, Nowruz 1404 was 2025-03-21.
    val nowruz = event("Sara", "1991-03-21", "1991-03-22", "RSCALE=PERSIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=1;BYMONTHDAY=1", "birthdays")
      .copy(person = Person("birthday", "", "jalali", 1, 1, 1370))
    val a = agenda(nowruz)
    val o = a.list("2026-01-01", "2027-01-01").single()
    assertEquals("2026-03-21", o.start)
    assertEquals("Sara · turns 35", o.title)
    assertEquals("Sara", a.list("1991-03-01", "1991-04-01").single().title)
    // 11 Dey 1370 was in 1992: counted in Gregorian years it would be one too many.
    val dey = Person("anniversary", "", "jalali", 10, 11, 1370)
    assertEquals("Us · 35 years", titleOn(event("Us", "1992-01-01", "1992-01-02").copy(person = dey), Zones.dayOf("2027-01-01")))
    assertEquals("Us", titleOn(event("Us", "1992-01-01", "1992-01-02").copy(person = dey.copy(year = null)), Zones.dayOf("2027-01-01")))
  }

  @Test fun daysListAllDayFirstAndLongEventsOnEveryDay() {
    val a = agenda(
      event("early", "2026-12-24T07:00", "2026-12-24T08:00"),
      event("trip", "2026-12-01", "2027-01-10"),
      event("night", "2026-12-24T23:00", "2026-12-25T01:00"),
      event("toMidnight", "2026-12-24T22:00", "2026-12-25T00:00"),
    )
    val day = Zones.dayOf("2026-12-24")
    val days = a.days(day..day + 1)
    assertEquals(listOf("trip", "early", "toMidnight", "night"), days[day]!!.map { it.event.id })
    assertEquals(listOf("trip", "night"), days[day + 1]!!.map { it.event.id })
  }

  @Test fun findsTheOccurrenceALinkNames() {
    val s = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;BYDAY=MO").copy(exdates = listOf("2026-12-14T10:00"))
    val r = event("r", "2026-12-22T15:00", "2026-12-22T16:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-21T10:00")
    val a = agenda(s, r, calendars = listOf(own.copy(visible = false)))
    val now = at("2026-12-13")
    assertEquals(at("2026-12-28T10:00"), a.find("s", "2026-12-28T10:00", now)!!.startAt)
    assertEquals("r", a.find("s", "2026-12-21T10:00", now)!!.event.id)
    assertEquals("r", a.find("r", null, now)!!.event.id)
    assertNull(a.find("s", "2026-12-14T10:00", now))
    assertNull(a.find("s", "2026-12-15T10:00", now))
    assertNull(a.find("s", "nonsense", now))
    assertEquals("the next one", "2026-12-21T10:00", a.find("s", null, now)!!.start)
    val over = agenda(event("o", "2026-01-05T10:00", "2026-01-05T11:00", "FREQ=DAILY;COUNT=3"))
    assertEquals("one that is over: the first", "2026-01-05T10:00", over.find("o", null, now)!!.start)
  }

  @Test fun rowsThatMakeNoSenseAreLeftOut() {
    val a = agenda(event("bad", "soon"), event("good", "2026-12-24T10:00"), event("orphan", "2026-12-24T11:00").copy(seriesId = "gone", originalStart = "2026-12-24T11:00"))
    assertEquals(listOf("good"), a.list("2026-12-24", "2026-12-25").map { it.event.id })
  }

  @Test fun tenThousandEventsAMonthAtATime() {
    val single = (0 until 9_600).map { i -> event("e$i", Zones.isoDay(Zones.dayOf("2020-01-01") + i / 3) + "T1${i % 10}:00") }
    val series = (0 until 400).map { i -> event("s$i", "2015-01-0${i % 9 + 1}T08:00", "2015-01-0${i % 9 + 1}T09:00", if (i % 2 == 0) "FREQ=WEEKLY" else "FREQ=WEEKLY;COUNT=20") }
    val a = agenda(*(single + series).toTypedArray(), calendars = listOf(own, birthdays))
    a.list("2023-01-01", "2023-02-01") // warm up
    val began = System.nanoTime()
    val month = a.list("2024-05-01", "2024-06-01")
    val took = (System.nanoTime() - began) / 1_000_000
    // Three a day and 200 weekly series.
    assertEquals(93, month.count { it.series == null })
    assertTrue(month.count { it.series != null } in 800..1000)
    assertTrue("took $took ms", took < 500)
  }

  @Test fun theNextAlertHoweverFar() {
    val quiet = listOf(own)
    fun next(e: Event, now: String) = agenda(e, calendars = quiet).nextAlertAt(at(now))
    val yearly = event("y", "2020-02-29", "2020-03-01", "FREQ=YEARLY").copy(alerts = listOf(Alert(40320), Alert(-540)))
    assertEquals(at("2028-02-01"), next(yearly, "2026-12-24"))
    assertEquals(at("2028-02-29T09:00"), next(yearly, "2028-02-10"))
    val single = event("e", "2026-12-24T10:00").copy(alerts = listOf(Alert(10), Alert(60), Alert(-20)))
    assertEquals(at("2026-12-24T09:00"), next(single, "2026-12-23"))
    assertEquals(at("2026-12-24T09:50"), next(single, "2026-12-24T09:00"))
    assertEquals(at("2026-12-24T10:20"), next(single, "2026-12-24T09:50"))
    assertNull(next(single, "2026-12-24T10:20"))
    assertNull(next(event("over", "2026-01-01T10:00", rrule = "FREQ=DAILY;COUNT=5").copy(alerts = listOf(Alert(0))), "2026-12-24"))
    // The one that comes next was moved away: the row's own time counts.
    val s = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY").copy(alerts = listOf(Alert(0)))
    val r = event("r", "2026-12-16T12:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-14T10:00", alerts = listOf(Alert(0)))
    assertEquals(at("2026-12-16T12:00"), agenda(s, r).nextAlertAt(at("2026-12-08")))
  }
}

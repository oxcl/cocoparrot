package app.coco.calendar.core

import app.coco.calendar.agenda
import app.coco.calendar.at
import app.coco.calendar.birthdays
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.reminder
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the month shows: which events have a mark, and how many of a day's marks fit. */
class MarkTest {
  private fun titled(title: String) = event("e", "2026-12-24T10:00").copy(title = title)
  private fun automatic(e: Event, calendar: EventCalendar = own) = Mark.automatic(e, calendar)

  @Test fun onlySomeEventsHaveAMarkByThemselves() {
    assertNull(automatic(titled("Sleep (after Night1)")))
    assertEquals(Mark(MarkIcon.MEETING, "Anna"), automatic(titled("Meeting with Anna")))
    assertEquals(Mark(MarkIcon.MEETING, "Anna"), automatic(titled("Meet with Anna")))
    assertEquals(Mark(MarkIcon.CALL, "Sam"), automatic(titled("Call with Sam")))
    assertEquals(Mark(MarkIcon.INTERVIEW, "TCF interview"), automatic(titled("TCF interview")))
    assertEquals("not a word of it", null, automatic(titled("Recall the parcel")))
    assertEquals(Mark(MarkIcon.BIRTHDAY, "Leo"), automatic(titled("Leo's birthday 🎂")))
    assertNull(automatic(titled("Buy Leo a birthday present")))
    assertNull("a reminder is a task", automatic(reminder("Call the bank", "2026-12-24T10:00")))
    val holiday = titled("New Year's Day").copy(organizer = Organizer("Holidays", "en.am#holiday@group.v.calendar.google.com"))
    assertEquals(Mark(MarkIcon.HOLIDAY, "New Year's Day"), automatic(holiday, google))
    val sara = titled("Sara").copy(person = Person(month = 12, day = 24))
    assertEquals(Mark(MarkIcon.BIRTHDAY, "Sara"), automatic(sara, birthdays))
    assertEquals(MarkIcon.FLOWER, automatic(sara.copy(person = Person("death", month = 12, day = 24)), birthdays)?.icon)
    assertNull(automatic(titled("Meeting pill"), EventCalendar("p", kind = CalendarKind.PILLS)))
  }

  private val day = Zones.dayOf("2026-12-24")
  private fun marks(vararg events: Event, chosen: List<EventMark> = emptyList()) = DayMarks.of(day, agenda(*events, marks = chosen).days(day..day)[day].orEmpty())

  @Test fun theChoiceCountsForTheSeriesAndBeforeTheAutomaticOne() {
    val shift = event("one", "2026-12-24T00:00", "2026-12-24T08:00", calendarId = "google").copy(seriesId = "series")
    val meeting = titled("Meeting with Anna")
    assertEquals(listOf(MarkIcon.NIGHT), marks(shift, chosen = listOf(EventMark("series", MarkIcon.NIGHT))).icons)
    assertEquals(emptyList<NamedMark>(), marks(meeting, chosen = listOf(EventMark("e", MarkIcon.NONE))).named)
    assertEquals(listOf(NamedMark(Mark(MarkIcon.MEETING, "Anna"), at("2026-12-24T10:00"))), marks(meeting, chosen = listOf(EventMark("e", null))).named)
  }

  @Test fun aShiftOverMidnightIsOnTheDayItStarts_andTheSameThingIsThereOnce() {
    val before = event("before", "2026-12-23T16:00", "2026-12-24T01:00")
    val a = event("a", "2026-12-24T16:00", "2026-12-25T01:00")
    val b = event("b", "2026-12-24T16:00", "2026-12-25T00:00", calendarId = "google")
    val chosen = listOf(EventMark("before", MarkIcon.NIGHT), EventMark("a", MarkIcon.MIDDLE), EventMark("b", MarkIcon.MIDDLE))
    assertEquals(DayMarks(listOf(MarkIcon.MIDDLE), emptyList()), marks(before, a, b, chosen = chosen))
    val trip = event("trip", "2026-12-23", "2026-12-26")
    assertEquals("all day: on every day", 1, marks(trip, chosen = listOf(EventMark("trip", MarkIcon.TRAVEL, "Rome"))).named.size)
  }

  private fun named(n: Int) = List(n) { NamedMark(Mark(MarkIcon.MEETING, "m$it"), 1L) }
  private fun DayMarks.inside(height: Float) = fit(height, circle = 25f, line = 15f, small = 12f)

  @Test fun timesGoBeforeNames_andWhatHasNoRoomIsCounted() {
    val shift = listOf(MarkIcon.NIGHT)
    val both = DayMarks(shift, named(2))
    assertEquals(both, both.inside(79f))
    assertEquals(both.copy(times = false), both.inside(55f))
    assertEquals(DayMarks(shift, named(1), false, 1), both.inside(54f))
    assertEquals(DayMarks(shift, emptyList(), false, 2), both.inside(30f))
    // Without a circle "+1" needs room below.
    assertEquals(DayMarks(emptyList(), named(1), false, 1), DayMarks(emptyList(), named(2)).inside(29f))
    assertEquals(DayMarks(emptyList(), emptyList(), false, 2), DayMarks(emptyList(), named(2)).inside(20f))
    assertEquals(DayMarks(shift, emptyList(), false, 2), DayMarks(shift + MarkIcon.STAR + MarkIcon.HEART, emptyList()).inside(60f))
  }
}

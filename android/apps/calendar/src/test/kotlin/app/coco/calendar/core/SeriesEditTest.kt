package app.coco.calendar.core

import app.coco.calendar.BERLIN
import app.coco.calendar.at
import app.coco.calendar.event
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as "an edit of many is the difference to what was shown" in workers/calendar/test/events.spec.ts. */
class SeriesEditTest {
  private val series = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;COUNT=6;BYDAY=MO")
    .copy(title = "Yoga", exdates = listOf("2026-12-14T10:00", "2027-01-04T10:00"))
  private val moved = row("moved", "2026-12-21T10:00", "2026-12-21T15:00", "2026-12-21T16:00").copy(location = "Park")
  private val other = row("other", "2026-12-28T10:00", "2026-12-29T10:00", "2026-12-29T11:00")
  private val rows = listOf(moved, other)

  private fun row(id: String, original: String, start: String, end: String) =
    event(id, start, end, uid = "s").copy(title = "Yoga", seriesId = "s", originalStart = original)

  private fun edit(scope: Scope, edited: Event, occurrence: String = "2026-12-21T10:00") =
    SeriesEdit.update(series, rows, edited, scope, occurrence, 5, { "new" })!!

  /** As the editor opens the moved occurrence. */
  private val shown = moved.copy(rrule = series.rrule)

  /** As it opens the occurrence on [start], which has no row. */
  private fun slot(start: String) = series.copy(start = start, end = Zones.wallText(Zones.wallMinutes(start) + 60))

  private fun EventChanges.list(): List<String> {
    val after = (listOf(series) + rows).associateBy { it.id } - delete.toSet() + put.associateBy { it.id }
    val agenda = Agenda(Snapshot(true, listOf(app.coco.calendar.own), after), BERLIN)
    return agenda.between(at("2026-12-01T00:00"), at("2027-01-31T00:00")).map {
      val start = Zones.toLocal(it.startAt, BERLIN)
      "${it.event.title} $start ${Zones.toLocal(it.endAt, BERLIN).drop(11)} ${it.event.location}".trim()
    }
  }

  @Test fun titleOnlyForAllKeepsTheSeriesTimeTheRowAndTheOthers() {
    val changes = edit(Scope.ALL, shown.copy(title = "Run"))
    assertEquals(listOf("Run 2026-12-07T10:00 11:00", "Run 2026-12-21T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Run 2027-01-11T10:00 11:00"), changes.list())
    assertEquals(series.exdates, changes.event!!.exdates)
  }

  @Test fun titleOnlyForTheFollowingTakesTheRowAlong() {
    val changes = edit(Scope.FOLLOWING, shown.copy(title = "Run"))
    val new = changes.event!!
    assertEquals(listOf("2026-12-21T10:00", "2026-12-21T11:00", "", "FREQ=WEEKLY;COUNT=4;BYDAY=MO"), listOf(new.start, new.end, new.location, new.rrule))
    assertEquals(listOf("2027-01-04T10:00"), new.exdates)
    assertEquals(listOf("new", "Run", "2026-12-21T15:00", "Park"), changes.put.single { it.id == "moved" }.let { listOf(it.seriesId, it.title, it.start, it.location) })
    assertEquals(listOf("Yoga 2026-12-07T10:00 11:00", "Run 2026-12-21T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Run 2027-01-11T10:00 11:00"), changes.list())
  }

  @Test fun aNewTimeOnAMovedOccurrenceGoesToTheSeriesWithItsLength() {
    val all = edit(Scope.ALL, Draft.withStart(shown, "2026-12-21T16:00"))
    assertEquals(listOf(7, 14, 21, 28).map { "Yoga 2026-12-${"%02d".format(it)}T16:00 17:00" } + listOf("Yoga 2027-01-04T16:00 17:00", "Yoga 2027-01-11T16:00 17:00"), all.list())
    val following = edit(Scope.FOLLOWING, Draft.withStart(shown, "2026-12-22T16:00"))
    assertEquals(
      listOf("Yoga 2026-12-07T10:00 11:00", "Yoga 2026-12-22T16:00 17:00", "Yoga 2026-12-29T16:00 17:00", "Yoga 2027-01-05T16:00 17:00", "Yoga 2027-01-12T16:00 17:00"),
      following.list(),
    )
  }

  @Test fun anEndAloneChangesOnlyTheLength() {
    val all = edit(Scope.ALL, slot("2027-01-11T10:00").copy(end = "2027-01-11T12:00"), "2027-01-11T10:00").event!!
    assertEquals("2026-12-07T10:00" to "2026-12-07T12:00", all.start to all.end)
    val following = edit(Scope.FOLLOWING, shown.copy(end = "2026-12-21T17:00"))
    assertEquals(listOf("Yoga 2026-12-07T10:00 11:00", "Yoga 2026-12-21T15:00 17:00 Park", "Yoga 2026-12-29T10:00 11:00", "Yoga 2027-01-11T10:00 12:00"), following.list())
  }

  @Test fun onlyTheDayChangedKeepsTheSeriesClockTimeAndWhatWasDeleted() {
    val drag = shown.copy(start = "2026-12-22T15:00", end = "2026-12-22T16:00")
    for ((scope, first) in listOf(Scope.ALL to "2026-12-08", Scope.FOLLOWING to "2026-12-07")) {
      assertEquals(
        listOf("Yoga ${first}T10:00 11:00", "Yoga 2026-12-22T15:00 16:00 Park", "Yoga 2026-12-29T10:00 11:00", "Yoga 2027-01-12T10:00 11:00"),
        edit(scope, drag).list(),
      )
    }
  }

  @Test fun onlyTheClockTimeChangedKeepsTheSeriesDay() {
    val new = edit(Scope.ALL, slot("2027-01-11T10:00").copy(start = "2027-01-11T12:00", end = "2027-01-11T13:00"), "2027-01-11T10:00").event!!
    assertEquals(listOf("2026-12-07T12:00", "2026-12-07T13:00", series.rrule), listOf(new.start, new.end, new.rrule))
  }

  @Test fun anNthWeekdayMovedByDaysDropsWhatNoLongerNamesAnOccurrence() {
    val club = event("c", "2027-01-12T10:00", "2027-01-12T11:00", "FREQ=MONTHLY;COUNT=3;BYDAY=2TU").copy(exdates = listOf("2027-02-09T10:00"))
    val new = SeriesEdit.update(club, emptyList(), Draft.withStart(club, "2027-01-13T10:00"), Scope.ALL, club.start, 5, { "new" })!!.event!!
    assertEquals("FREQ=MONTHLY;COUNT=3;BYDAY=2WE" to emptyList<String>(), new.rrule to new.exdates)
  }

  @Test fun switchingToAllDayMakesTheUntilADateAndBack() {
    val daily = event("u", "2027-01-04T10:00", "2027-01-04T11:00", "FREQ=DAILY;UNTIL=20270110T235900")
    val day = SeriesEdit.update(daily, emptyList(), daily.copy(allDay = true, start = "2027-01-04", end = "2027-01-05"), Scope.ALL, daily.start, 5, { "new" })!!.event!!
    assertEquals("FREQ=DAILY;UNTIL=20270110", day.rrule)
    val timed = SeriesEdit.update(day, emptyList(), day.copy(allDay = false, start = "2027-01-04T10:00", end = "2027-01-04T11:00"), Scope.ALL, day.start, 5, { "new" })!!.event!!
    assertEquals(false to "FREQ=DAILY;UNTIL=20270110", timed.allDay to timed.rrule)
  }

  @Test fun changingAllDayChangesStartAndLength() {
    val new = edit(Scope.ALL, shown.copy(allDay = true, start = "2026-12-21", end = "2026-12-22")).event!!
    assertEquals(listOf(true, "2026-12-07", "2026-12-08"), listOf(new.allDay, new.start, new.end))
  }

  @Test fun aRowThatIsAllDayInATimedSeriesLeavesTheSeriesTimed() {
    val day = moved.copy(allDay = true, start = "2026-12-21", end = "2026-12-22")
    val edited = day.copy(rrule = series.rrule, start = "2026-12-22", end = "2026-12-24")
    val new = SeriesEdit.update(series, listOf(day), edited, Scope.ALL, "2026-12-21T10:00", 5, { "new" })!!.event!!
    assertEquals(listOf(false, "2026-12-08T10:00", "2026-12-08T11:00"), listOf(new.allDay, new.start, new.end))
  }

  @Test fun biweeklyMondayAndFridayMovedADayBackStaysInTheSameWeeks() {
    val gym = event("g", "2027-01-04T10:00", "2027-01-04T11:00", "FREQ=WEEKLY;INTERVAL=2;COUNT=4;BYDAY=MO,FR")
    val new = SeriesEdit.update(gym, emptyList(), Draft.withStart(gym, "2027-01-03T10:00"), Scope.ALL, gym.start, 5, { "new" })!!.event!!
    val days = Agenda(Snapshot(true, listOf(app.coco.calendar.own), mapOf(new.id to new)), BERLIN).between(at("2027-01-01T00:00"), at("2027-02-28T00:00")).map { it.start }
    assertEquals(listOf("2027-01-03T10:00", "2027-01-07T10:00", "2027-01-17T10:00", "2027-01-21T10:00"), days)
  }

  @Test fun aYearlyNthWeekdayMovesWithItsDay() {
    assertEquals("FREQ=YEARLY;BYMONTH=4;BYDAY=3WE", SeriesEdit.movedRule("FREQ=YEARLY;BYMONTH=3;BYDAY=2TU", "2026-03-10", "2026-04-15"))
  }
}

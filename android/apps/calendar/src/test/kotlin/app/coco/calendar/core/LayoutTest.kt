package app.coco.calendar.core

import app.coco.calendar.BERLIN
import app.coco.calendar.agenda
import app.coco.calendar.event
import app.coco.core.calendar.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {
  private val monday = Zones.dayOf("2026-12-07")
  private val week = monday..monday + 6
  private fun on(vararg events: Event) = agenda(*events).days(week).values.flatten().distinct()

  @Test fun anEventOverSeveralDaysIsOneBarCutAtTheWeek() {
    val row = barRow(week, on(event("trip", "2026-12-05", "2026-12-10"), event("dentist", "2026-12-08T10:00", "2026-12-08T11:00")), 3)
    val trip = row.bars.first { it.occurrence.title == "trip" }
    assertEquals(listOf(0, 0, 2), listOf(trip.lane, trip.from, trip.to))
    assertEquals(1, row.bars.first { it.occurrence.title == "dentist" }.lane)
    assertEquals(List(7) { 0 }, row.more)
  }

  @Test fun whatDoesNotFitIsCountedAndTakesNoLineFromOtherDays() {
    val events = (1..4).map { event("e$it", "2026-12-07T1$it:00") }.toTypedArray()
    val row = barRow(week, on(*events, event("a", "2026-12-08T09:00"), event("b", "2026-12-08T10:00"), event("c", "2026-12-08T11:00")), 3)
    assertEquals(2, row.bars.count { it.from == 0 })
    assertEquals(2, row.more[0])
    assertEquals(3, row.bars.count { it.from == 1 })
    assertEquals(0, row.more[1])
  }

  @Test fun aBarHiddenByOneDayIsCountedOnAllItsDays() {
    val events = arrayOf(event("a", "2026-12-07", "2026-12-09"), event("b", "2026-12-07", "2026-12-09"), event("c", "2026-12-08T10:00"), event("d", "2026-12-08T11:00"))
    val row = barRow(week, on(*events), 2)
    // Tuesday gives its second line to "+3", so the second bar goes from Monday too.
    assertEquals(listOf(1, 3), row.more.take(2))
    assertEquals(listOf("a"), row.bars.map { it.occurrence.title })
  }

  @Test fun overlappingBlocksStandSideBySideAndUseFreeRoom() {
    val s = slots(listOf(540 to 660, 570 to 600, 570 to 600, 615 to 645, 720 to 750))
    assertEquals(listOf(3, 3, 3, 3, 1), s.map { it.columns })
    assertEquals(listOf(0, 1, 2, 1, 0), s.map { it.column })
    // The one after the two short ones has their room too.
    assertEquals(2, s[3].span)
    assertEquals(1, s[0].span)
  }

  @Test fun aBlockOverMidnightIsCutPerDay() {
    val o = on(event("night", "2026-12-07T23:00", "2026-12-08T01:00")).single()
    assertEquals(1380 to 1440, o.minutesOn(monday, BERLIN))
    assertEquals(0 to 60, o.minutesOn(monday + 1, BERLIN))
    assertEquals(600 to 630, on(event("moment", "2026-12-09T10:00")).single().minutesOn(monday + 2, BERLIN))
  }
}

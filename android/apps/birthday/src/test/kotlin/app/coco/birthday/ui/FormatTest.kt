package app.coco.birthday.ui

import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.DEATH
import app.coco.birthday.data.EventDto
import app.coco.birthday.data.PersonDto
import app.coco.birthday.data.SettingsDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {
  private val gregorian = EventDto(BIRTHDAY, month = 7, day = 14, next = "2027-07-14", nextDate = "2027-07-14", turning = 36)
  private val shamsi = EventDto(BIRTHDAY, calendar = "jalali", month = 4, day = 23, next = "2027-07-14", nextDate = "1406-04-23")

  /** ~ stands for a space that doesn't break. */
  private val String.spaced get() = replace('~', '\u00A0')

  @Test fun showsBothCalendars_theDatesOwnFirst() {
    assertEquals("14~July~· 23~Tir".spaced, dateText(gregorian))
    assertEquals("23~Tir~· 14~July".spaced, dateText(shamsi))
  }

  @Test fun describesWithTheAge() {
    assertEquals("Birthday~· turns~36".spaced, describe(gregorian))
    assertEquals("Birthday", describe(shamsi))
    assertEquals("Passed away~· 3~years".spaced, describe(gregorian.copy(kind = DEATH, turning = 3)))
  }

  @Test fun withoutTheServersDate_showsTheOwnMonthAndDay() {
    assertEquals("14~July".spaced, dateText(gregorian.copy(nextDate = null)))
    assertEquals("23~Tir".spaced, dateText(shamsi.copy(nextDate = null)))
  }

  @Test fun saysWhenInWords() {
    assertEquals("In 30~days".spaced, whenText(30))
    assertEquals("In 1~month".spaced, whenText(31))
    assertEquals("In 6~months".spaced, whenText(183))
  }

  @Test fun tellsTheWeekdayAndWhenItBegan() {
    assertEquals("Turns~36 on Wednesday".spaced, dayAndAge(gregorian.copy(daysAway = 3)))
    assertEquals("Turns~36, on a Wednesday".spaced, dayAndAge(gregorian.copy(daysAway = 150)))
    assertEquals("Turns~36".spaced, dayAndAge(gregorian))
    assertEquals("Born 14~July~1991~· 23~Tir~1370".spaced, beganText(gregorian.copy(month = 7, day = 14, year = 1991)))
    assertEquals(null, beganText(gregorian))
  }

  @Test fun saysWhenRemindersGoOut() {
    val settings = SettingsDto("UTC", listOf(8, 18), daysBefore = 3)
    assertEquals("3~days before and on the day, at 08:00 and 18:00.".spaced, reminderText(true, settings))
    assertEquals("On the day, at 08:00 and 18:00.", reminderText(false, settings))
  }

  @Test fun theListsBlocks_areByHowSoon() {
    assertEquals(listOf("Today", "Next 7 days", "Next 7 days", "Next 30 days", "Later"), listOf(0, 1, 7, 30, 31).map(::soonText))
  }

  @Test fun everyDate_isARowOfItsOwn_theSoonestFirst() {
    val zoe = PersonDto(id = "z", name = "Zoe", events = listOf(gregorian.copy(daysAway = 2), gregorian.copy(kind = DEATH, daysAway = 90)))
    val ali = PersonDto(id = "a", name = "Ali", events = listOf(gregorian.copy(daysAway = 40)))
    fun rows(query: String) = datesOf(listOf(ali, zoe), query).map { it.person.name to it.event.kind }
    assertEquals(listOf("Zoe" to BIRTHDAY, "Ali" to BIRTHDAY, "Zoe" to DEATH), rows(""))
    assertEquals(listOf("Zoe" to DEATH), rows("passed"))
    assertEquals(3, datesOf(listOf(ali, zoe), "").map { it.key }.distinct().size)
  }

  @Test fun searchesNamesNotesAndDates() {
    val p = PersonDto(name = "Mia Thompson", notes = "Likes trail running", presents = listOf("Blue scarf"), events = listOf(gregorian))
    listOf("", "mia", "trail mia", "scarf", "july", "23 tir", "تیر").forEach { assertTrue(it, matches(PersonDate(p, gregorian), it)) }
    assertFalse(matches(PersonDate(p, gregorian), "mia august"))
  }
}

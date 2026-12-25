package app.coco.core.calendar

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarFixturesTest {
  private val fixtures = Json.parseToJsonElement(File(System.getProperty("coco.fixtures"), "calendar.json").readText()).jsonObject

  private fun date(a: kotlinx.serialization.json.JsonElement) = a.jsonArray.let { CalDate(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int, it[2].jsonPrimitive.int) }

  @Test fun anchors_convertBothWays() {
    for (a in fixtures.getValue("anchors").jsonArray.map { it.jsonObject }) {
      val j = date(a.getValue("jalali"))
      val g = date(a.getValue("gregorian"))
      assertEquals(a.getValue("name").toString(), g, Cal.convert(j, Calendar.Jalali, Calendar.Gregorian))
      assertEquals(a.getValue("name").toString(), j, Cal.convert(g, Calendar.Gregorian, Calendar.Jalali))
    }
  }

  @Test fun leapYears() {
    for (y in fixtures.getValue("leapJalali").jsonArray) assertTrue("$y", Cal.isLeap(Calendar.Jalali, y.jsonPrimitive.int))
    for (y in fixtures.getValue("commonJalali").jsonArray) assertFalse("$y", Cal.isLeap(Calendar.Jalali, y.jsonPrimitive.int))
  }

  @Test fun nextOccurrence() {
    for (c in fixtures.getValue("nextOccurrence").jsonArray.map { it.jsonObject }) {
      val cal = Calendar.of(c.getValue("calendar").jsonPrimitive.content)
      val today = date(c.getValue("today"))
      val o = Cal.nextOccurrence(cal, c.getValue("m").jsonPrimitive.int, c.getValue("d").jsonPrimitive.int, today)
      assertEquals(date(c.getValue("date")), o.date)
      assertEquals(date(c.getValue("gregorian")), Cal.fromDayNumber(Calendar.Gregorian, o.dayNumber))
      assertEquals(c.getValue("daysAway").jsonPrimitive.int.toLong(), Cal.daysUntil(today, o.dayNumber))
    }
  }

  @Test fun roundTripsTwoCenturies() {
    val start = Cal.toDayNumber(Calendar.Gregorian, CalDate(1950, 1, 1))
    for (n in start until start + 366 * 200) {
      val j = Cal.fromDayNumber(Calendar.Jalali, n)
      assertTrue(j.m in 1..12 && j.d in 1..Cal.daysInMonth(Calendar.Jalali, j.y, j.m))
      assertEquals(n, Cal.toDayNumber(Calendar.Jalali, j))
      assertEquals(n, Cal.toDayNumber(Calendar.Gregorian, Cal.fromDayNumber(Calendar.Gregorian, n)))
    }
  }

  @Test fun validationAndText() {
    assertTrue(Cal.validMonthDay(Calendar.Jalali, 12, 30))
    assertFalse(Cal.validMonthDay(Calendar.Jalali, 7, 31))
    assertTrue(Cal.validMonthDay(Calendar.Gregorian, 2, 29))
    assertFalse(Cal.validMonthDay(Calendar.Gregorian, 2, 30))
    assertEquals(CalDate(1404, 12, 29), Cal.occurrenceIn(Calendar.Jalali, 1404, 12, 30))
    assertEquals("29 Azar 1405", Cal.format(Calendar.Jalali, CalDate(1405, 9, 29)))
    assertEquals("فروردین", Cal.monthName(Calendar.Jalali, 1, Lang.Fa))
    assertEquals("2026-03-04", CalDate(2026, 3, 4).iso())
    assertEquals(CalDate(2026, 3, 4), CalDate.parseIso("2026-03-04"))
  }

  @Test fun reanchor_convertsAFormsDate() {
    val today = CalDate(2026, 12, 20)
    // With a year the exact day converts: 1 Farvardin 1405 is 21 March 2026.
    assertEquals(YearlyDate(3, 21, 2026), Cal.reanchor(Calendar.Jalali, Calendar.Gregorian, YearlyDate(1, 1, 1405), today))
    assertEquals(YearlyDate(1, 1, 1405), Cal.reanchor(Calendar.Gregorian, Calendar.Jalali, YearlyDate(3, 21, 2026), today))
    // Without one it is the next time the date comes round: 14 July is next in 2027 = 23 Tir 1406.
    assertEquals(YearlyDate(4, 23, null), Cal.reanchor(Calendar.Gregorian, Calendar.Jalali, YearlyDate(7, 14, null), today))
    assertEquals(YearlyDate(7, 14, null), Cal.reanchor(Calendar.Jalali, Calendar.Gregorian, YearlyDate(4, 23, null), today))
    // Nothing to convert, or nothing valid: unchanged.
    assertEquals(YearlyDate(7, 14, null), Cal.reanchor(Calendar.Gregorian, Calendar.Gregorian, YearlyDate(7, 14, null), today))
    assertEquals(YearlyDate(7, 31, null), Cal.reanchor(Calendar.Jalali, Calendar.Gregorian, YearlyDate(7, 31, null), today))
  }

  @Test fun weekdays() {
    // 2026-12-21 is a Monday; 1 Farvardin 1405 (2026-03-21) a Saturday.
    assertEquals(0, Cal.weekday(Cal.toDayNumber(Calendar.Gregorian, CalDate(2026, 12, 21))))
    assertEquals(5, Cal.weekday(Cal.toDayNumber(Calendar.Jalali, CalDate(1405, 1, 1))))
    assertEquals(0, Cal.firstColumn(Calendar.Jalali, 1405, 1, Cal.weekStart(Calendar.Jalali)))
    assertEquals(3, Cal.firstColumn(Calendar.Gregorian, 2026, 1, 0)) // 1 Jan 2026 is a Thursday
  }
}

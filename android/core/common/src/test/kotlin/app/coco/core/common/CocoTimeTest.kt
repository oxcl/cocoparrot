package app.coco.core.common

import app.coco.core.calendar.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class CocoTimeTest {
  private val zone = ZoneId.of("Europe/Berlin")
  private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
  private val now = at(2026, 12, 18, 15, 0)

  @Test fun today_showsTheTime_in24hOr12h() {
    assertEquals("09:05", CocoTime.short(at(2026, 12, 18, 9, 5), now, zone, Locale.US))
    assertEquals("9:05 AM", CocoTime.short(at(2026, 12, 18, 9, 5), now, zone, Locale.US, use24Hour = false))
    assertEquals("00:01", CocoTime.short(at(2026, 12, 18, 0, 1), now, zone, Locale.US))
  }

  @Test fun earlierThisYear_showsTheDay() {
    assertEquals("Dec 17", CocoTime.short(at(2026, 12, 17, 23, 59), now, zone, Locale.US))
    assertEquals("Jan 2", CocoTime.short(at(2026, 1, 2, 8, 0), now, zone, Locale.US))
  }

  @Test fun earlierYears_includeTheYear() {
    assertEquals("Dec 31, 2025", CocoTime.short(at(2025, 12, 31, 23, 0), now, zone, Locale.US))
  }

  @Test fun todayDependsOnTheZone() {
    // 23:30 in Berlin on the 17th is already the 18th in Tokyo.
    val t = at(2026, 12, 17, 23, 30)
    assertEquals("Dec 17", CocoTime.short(t, now, zone, Locale.US))
    assertEquals("07:30", CocoTime.short(t, now, ZoneId.of("Asia/Tokyo"), Locale.US))
  }

  @Test fun full() {
    assertEquals("Dec 18, 2026 09:05", CocoTime.full(at(2026, 12, 18, 9, 5), zone, Locale.US))
    assertEquals("Dec 18, 2026 9:05 PM", CocoTime.full(at(2026, 12, 18, 21, 5), zone, Locale.US, use24Hour = false))
  }

  @Test fun withACalendar_bothAreShown_preferredFirst() {
    val t = at(2026, 12, 17, 23, 59)
    assertEquals("Dec 17 · 26 Azar", CocoTime.short(t, now, zone, Locale.US, calendar = Calendar.Gregorian))
    assertEquals("26 Azar · Dec 17", CocoTime.short(t, now, zone, Locale.US, calendar = Calendar.Jalali))
    assertEquals("Dec 31, 2025 · 10 Dey 1404", CocoTime.short(at(2025, 12, 31, 23, 0), now, zone, Locale.US, calendar = Calendar.Gregorian))
    assertEquals("09:05", CocoTime.short(at(2026, 12, 18, 9, 5), now, zone, Locale.US, calendar = Calendar.Jalali))
  }

  @Test fun fullWithACalendar() {
    assertEquals("27 Azar 1405 · Dec 18, 2026 09:05", CocoTime.full(at(2026, 12, 18, 9, 5), zone, Locale.US, calendar = Calendar.Jalali))
  }
}

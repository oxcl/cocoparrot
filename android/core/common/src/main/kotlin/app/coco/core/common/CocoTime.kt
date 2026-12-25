package app.coco.core.common

import android.content.Context
import android.text.format.DateFormat
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How every Coco list shows a time: "14:05" (or "2:05 PM") today, "Dec 16" earlier this year, "Dec 16, 2025" before.
 * With a [Calendar] (the user's preferred one) the date is written in both calendars, the preferred one first:
 * "Dec 16 · 25 Azar" or "25 Azar · Dec 16" (docs/SHARED.md §7). Without one it is Gregorian only.
 * Pure JVM so it's unit-tested; the Context overloads follow the phone's 12/24-hour setting.
 */
object CocoTime {
  fun short(
    millis: Long,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    use24Hour: Boolean = true,
    calendar: Calendar? = null,
  ): String {
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone)
    if (t.toLocalDate() == today.toLocalDate()) return DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale).format(t)
    val year = date(t, calendar ?: Calendar.Gregorian).y != date(today, calendar ?: Calendar.Gregorian).y
    return day(t, locale, year, calendar)
  }

  /** Date and time in full, e.g. a message header: "Dec 16, 2025 · 25 Azar 1404 14:05". */
  fun full(
    millis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    use24Hour: Boolean = true,
    calendar: Calendar? = null,
  ): String {
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    return day(t, locale, year = true, calendar) + " " + DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale).format(t)
  }

  fun short(context: Context, millis: Long, calendar: Calendar? = null): String =
    short(millis, use24Hour = DateFormat.is24HourFormat(context), calendar = calendar)

  fun full(context: Context, millis: Long, calendar: Calendar? = null): String =
    full(millis, use24Hour = DateFormat.is24HourFormat(context), calendar = calendar)

  private fun date(t: ZonedDateTime, cal: Calendar): CalDate =
    Cal.fromDayNumber(cal, t.toLocalDate().toEpochDay())

  /** The day in [calendar] first and the other calendar beside it; just the Gregorian day when there is no calendar. */
  private fun day(t: ZonedDateTime, locale: Locale, year: Boolean, calendar: Calendar?): String {
    val gregorian = DateTimeFormatter.ofPattern(if (year) "MMM d, yyyy" else "MMM d", locale).format(t)
    if (calendar == null) return gregorian
    val jalali = Cal.format(Calendar.Jalali, date(t, Calendar.Jalali), year = year)
    return if (calendar == Calendar.Jalali) "$jalali · $gregorian" else "$gregorian · $jalali"
  }
}

package app.coco.calendar.core

import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Zones

/** Times and dates in words, on this phone's clock; dates in both calendars (docs/SHARED.md §7). */
object EventText {
  /** "15:00", or "3:00 PM". */
  fun clock(time: Long, zone: String, use24Hour: Boolean): String {
    val local = Zones.toLocal(time, zone).drop(11)
    if (use24Hour) return local
    val hour = local.take(2).toInt()
    return "${(hour + 11) % 12 + 1}${local.drop(2)} ${if (hour < 12) "AM" else "PM"}"
  }

  /** "24 December · 3 Dey", "24–26 December · 3–5 Dey"; [year] adds the years. */
  fun dates(first: Long, last: Long = first, year: Boolean = false): String =
    listOf(Calendar.Gregorian, Calendar.Jalali).joinToString(" · ") { cal ->
      val a = Cal.fromDayNumber(cal, first)
      val b = Cal.fromDayNumber(cal, last)
      when {
        first == last -> Cal.format(cal, a, year = year)
        a.y == b.y && a.m == b.m -> "${a.d}–" + Cal.format(cal, b, year = year)
        else -> Cal.format(cal, a, year = year && a.y != b.y) + " – " + Cal.format(cal, b, year = year)
      }
    }

  /** The day to write by the end: an all-day event's last day, else the day of the end's clock time (also at 00:00). */
  fun endDay(startAt: Long, endAt: Long, allDay: Boolean, zone: String): Long =
    Zones.dayOf(Zones.toLocal(if (allDay) maxOf(startAt, endAt - 1) else endAt, zone))

  /** "15:00–16:00", just the start for an event without length; "23:00 – 25 December 01:00" over midnight. */
  fun times(o: Occurrence, zone: String, use24Hour: Boolean): String {
    val start = clock(o.startAt, zone, use24Hour)
    if (o.endAt <= o.startAt) return start
    val end = clock(o.endAt, zone, use24Hour)
    if (o.firstDay == o.lastDay) return "$start–$end"
    return "$start – ${Cal.format(Calendar.Gregorian, Cal.fromDayNumber(Calendar.Gregorian, Zones.dayOf(Zones.toLocal(o.endAt, zone))), year = false)} $end"
  }

  /** A reminder's text when it rings [now], after how long until then: "15:00–16:00 · Room 2", "24 December · 3 Dey". */
  fun reminder(o: Occurrence, now: Long, zone: String, use24Hour: Boolean): String {
    val days = o.firstDay - Zones.dayOf(Zones.toLocal(now, zone))
    val date = if (o.allDay || days > 1) dates(o.firstDay, if (o.allDay) o.lastDay else o.firstDay) else null
    return listOfNotNull(
      date,
      if (o.allDay) null else times(o, zone, use24Hour),
      o.event.location.lineSequence().joinToString(", ") { it.trim() }.ifBlank { null },
      // What is planned to be given.
      o.event.notes.takeIf { o.event.person != null && it.isNotBlank() },
    ).joinToString(" · ")
  }
}

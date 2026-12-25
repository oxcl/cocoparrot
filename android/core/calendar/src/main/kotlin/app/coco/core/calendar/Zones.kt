package app.coco.core.calendar

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

// Wall-clock time in a time zone <-> the moment it is (epoch ms). A local time is "YYYY-MM-DDTHH:MM", a date
// "YYYY-MM-DD". Twin of packages/calendar zones.ts.
object Zones {
  private val known = ConcurrentHashMap<String, ZoneId>()

  private fun find(name: String): ZoneId? {
    if (name.isEmpty() || !name[0].isLetter()) return null
    known[name]?.let { return it }
    val zone = runCatching { ZoneId.of(name, ZoneId.SHORT_IDS) }.getOrNull()
      ?: ZoneId.getAvailableZoneIds().firstOrNull { it.equals(name, ignoreCase = true) }?.let(ZoneId::of)
    return zone?.also { known[name] = it }
  }

  /** An IANA time zone name this phone knows. */
  fun isTimeZone(name: String): Boolean = find(name) != null

  /** The zone of that name; an unknown one counts as UTC. */
  fun of(name: String): ZoneId = find(name) ?: ZoneOffset.UTC

  /**
   * The moment (epoch ms) a wall clock in [timeZone] shows [local] (a local time, or a date for its midnight). A time that
   * daylight saving skips moves forward by the gap; one that comes twice is the first.
   */
  fun toEpoch(local: String, timeZone: String): Long {
    val minutes = wallMinutes(local)
    val wall = LocalDateTime.ofEpochSecond(minutes * 60, 0, ZoneOffset.UTC)
    return wall.atZone(of(timeZone)).toInstant().toEpochMilli() // java.time's own rule is the one we want
  }

  /** What a wall clock in [timeZone] shows at a moment. */
  fun toLocal(at: Long, timeZone: String): String {
    val instant = Instant.ofEpochMilli(at)
    val offset = of(timeZone).rules.getOffset(instant).totalSeconds
    return wallText(Math.floorDiv(Math.floorDiv(at, 1000L) + offset, 60L))
  }

  /** Minutes on the wall clock since 1970-01-01T00:00 of a local time (or of a date's midnight). */
  fun wallMinutes(local: String): Long {
    val time = if (local.length > 10) local.substring(11, 13).toInt() * 60 + local.substring(14, 16).toInt() else 0
    return dayOf(local) * 1440 + time
  }

  /** The other way. */
  fun wallText(minutes: Long): String {
    val rest = Math.floorMod(minutes, 1440L).toInt()
    return isoDay(Math.floorDiv(minutes, 1440L)) + "T" + two(rest / 60) + ":" + two(rest % 60)
  }

  /** The day number of a local time or date. */
  fun dayOf(local: String): Long = Cal.toDayNumber(Calendar.Gregorian, requireNotNull(CalDate.parseIso(local.take(10))) { "Not a local date: $local" })

  /** The Gregorian date of a day number, "YYYY-MM-DD". */
  fun isoDay(day: Long): String {
    val (y, m, d) = Cal.fromDayNumber(Calendar.Gregorian, day)
    return y.toString().padStart(4, '0') + "-" + two(m) + "-" + two(d)
  }

  private fun two(n: Int) = if (n < 10) "0$n" else "$n"
}

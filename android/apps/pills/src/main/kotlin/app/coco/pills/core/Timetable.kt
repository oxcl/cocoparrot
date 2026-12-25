package app.coco.pills.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** What became of a due time: recorded as [TAKEN], [SKIPPED] or [MISSED], or still [DUE] (answerable) or [UPCOMING]. */
enum class State { TAKEN, SKIPPED, MISSED, DUE, UPCOMING }

/** One due time of a pill. [unrecorded]: missed only because its window passed, nobody has written the record yet. */
data class Occurrence(val dueAt: Long, val state: State, val windowEnd: Long, val unrecorded: Boolean = false)

/**
 * When a pill is due and what became of each dose. The same logic as workers/pills/src/schedule.ts, tested against the
 * same cases (workers/pills/fixtures/schedule.json). docs/pills/API.md "Schedule".
 */
object Timetable {
  private const val MINUTE = 60_000L
  private const val MAX_CYCLES = 200_000

  /** The instant a wall clock in [zone] shows [date] at [time]. java.time resolves doubles and gaps as the server does. */
  fun zoned(date: LocalDate, hh: Int, mm: Int, zone: ZoneId): Long =
    ZonedDateTime.of(date, LocalTime.of(hh, mm), zone).toInstant().toEpochMilli()

  fun localDate(ms: Long, zone: ZoneId): LocalDate = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

  fun endOfLocalDay(ms: Long, zone: ZoneId): Long = zoned(localDate(ms, zone).plusDays(1), 0, 0, zone) - 1

  /** The [k]-th date of a calendar cycle: every × k days, weeks or months after the start. */
  fun cycleDate(s: Schedule.Calendar, k: Int): LocalDate {
    val start = LocalDate.parse(s.start)
    return when (s.unit) {
      "month" -> start.plusMonths(k.toLong() * s.every)
      "week" -> start.plusDays(k.toLong() * s.every * 7)
      else -> start.plusDays(k.toLong() * s.every)
    }
  }

  private fun windowEnd(dueAt: Long, nextDueAt: Long?, missedAfterMin: Int) = minOf(dueAt + missedAfterMin * MINUTE, nextDueAt ?: Long.MAX_VALUE)

  private fun clock(t: String): Pair<Int, Int> = t.substring(0, 2).toInt() to t.substring(3, 5).toInt()

  /** The due instants of a calendar schedule from about [from] up to and including the first one after [until]. */
  private fun calendarDueTimes(s: Schedule.Calendar, zone: ZoneId, from: Long, until: Long): List<Long> {
    val times = s.times.distinct().sorted().map(::clock)
    val out = ArrayList<Long>()
    var k = 0
    if (s.unit != "month") {
      val step = s.every * if (s.unit == "week") 7 else 1
      val days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(s.start), localDate(from, zone))
      k = maxOf(0L, Math.floorDiv(days, step.toLong()) - 1).toInt()
    }
    while (k < MAX_CYCLES) {
      val date = cycleDate(s, k)
      for ((hh, mm) in times) {
        val due = zoned(date, hh, mm, zone)
        out.add(due)
        if (due > until) return out
      }
      k++
    }
    return out
  }

  /**
   * Every dose of [p] due in [from]..[until] with what became of it, oldest first. [records] are the recorded doses by
   * due time. Doses before `startAt` or after `archivedAt` don't exist. An interval counted from the last intake is
   * followed from the start of the schedule and ends at the first dose still waiting.
   */
  fun occurrences(p: Pill, records: DoseRecords, zone: ZoneId, now: Long, from: Long, until: Long): List<Occurrence> {
    val limit = minOf(until, p.archivedAt ?: Long.MAX_VALUE)
    fun stateOf(dueAt: Long, nextDueAt: Long?): Occurrence {
      val end = windowEnd(dueAt, nextDueAt, p.missedAfterMin)
      records[dueAt]?.let { return Occurrence(dueAt, State.valueOf(it.status.uppercase()), end) }
      if (now >= end) return Occurrence(dueAt, State.MISSED, end, unrecorded = true)
      return Occurrence(dueAt, if (dueAt <= now) State.DUE else State.UPCOMING, end)
    }
    val out = ArrayList<Occurrence>()
    when (val s = p.schedule) {
      is Schedule.Calendar -> {
        val dues = calendarDueTimes(s, zone, maxOf(from, p.startAt), limit).filter { it >= p.startAt }
        dues.forEachIndexed { i, due -> if (due in from..limit) out.add(stateOf(due, dues.getOrNull(i + 1))) }
      }
      is Schedule.Interval -> {
        val step = s.everyMinutes * MINUTE
        if (s.from == "clock") {
          var n = maxOf(0L, Math.floorDiv(maxOf(from, p.startAt) - s.first, step) - 1)
          while (true) {
            val due = s.first + n * step
            if (due > limit) break
            if (due >= from && due >= p.startAt) out.add(stateOf(due, due + step))
            n++
          }
        } else {
          var due = maxOf(s.first, p.startAt)
          var i = 0
          while (due <= limit && i++ < MAX_CYCLES) {
            val rec = records[due]
            val o = stateOf(due, due + step)
            if (due >= from) out.add(o)
            due = when {
              rec?.status == TAKEN -> maxOf(rec.at + step, due + MINUTE)
              rec != null || o.state == State.MISSED -> due + step
              else -> break
            }
          }
        }
      }
    }
    return out
  }

  /** The doses that are missed because their window passed but have no record yet: the records a device must write. */
  fun missedWithoutRecord(occ: List<Occurrence>): List<Long> = occ.filter { it.unrecorded }.map { it.dueAt }

  /** The next dose that is not answered: the one due now (if any), else the next coming. Null when nothing is left. */
  fun nextDose(p: Pill, records: DoseRecords, zone: ZoneId, now: Long): Occurrence? {
    val horizon = now + 400 * 86_400_000L
    return occurrences(p, records, zone, now, maxOf(p.startAt, now - 2 * 86_400_000L), horizon).firstOrNull { it.state == State.DUE || it.state == State.UPCOMING }
  }

  /** Plain words for a schedule, for lists. */
  fun describe(s: Schedule): String = when (s) {
    is Schedule.Interval -> {
      val every = if (s.everyMinutes % 60 == 0) "${s.everyMinutes / 60} hour${if (s.everyMinutes == 60) "" else "s"}" else "${s.everyMinutes} minutes"
      "Every $every" + if (s.from == "taken") ", from the last dose" else ""
    }
    is Schedule.Calendar -> {
      val unit = if (s.every == 1) s.unit else "${s.every} ${s.unit}s"
      "Every $unit at ${s.times.sorted().joinToString(", ")}"
    }
  }
}

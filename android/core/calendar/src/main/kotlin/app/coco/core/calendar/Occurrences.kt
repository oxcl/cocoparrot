package app.coco.core.calendar

// An event's occurrences as moments: the rule's dates (Recurrence.kt) with the event's wall-clock time in its zone, minus
// exdates, with the rows that replace one. docs/calendar/API.md "Event" and "Repeating"; twin of occurrences.ts.

/** The part of an event that says when it is. All-day: dates, [end] exclusive. Else "YYYY-MM-DDTHH:MM" in [timeZone]. */
data class EventTime(val start: String, val end: String, val allDay: Boolean, val timeZone: String)

/** One occurrence. [start] says which: its start in the series' form and zone, also when [replacing] moved it. */
data class EventOccurrence<R>(
  val start: String,
  /** When it really is, epoch ms. */
  val startAt: Long,
  val endAt: Long,
  /** The row that takes its place. */
  val replacing: R?,
)

/** Two series made of one; see [Occurrences.split]. */
data class SplitRule(val before: String, val after: String)

object Occurrences {
  private const val DAY = 86_400_000L

  /** When an event (its first occurrence) is: start and end, epoch ms. All-day events go from midnight to midnight in [allDayZone]. */
  fun times(event: EventTime, allDayZone: String): Pair<Long, Long> {
    if (event.allDay) return Zones.toEpoch(event.start.take(10), allDayZone) to Zones.toEpoch(event.end.take(10), allDayZone)
    val startAt = Zones.toEpoch(event.start, event.timeZone)
    // A start that daylight saving skipped has moved: the end moves with it, so the length stays.
    if (Zones.toLocal(startAt, event.timeZone) != event.start) {
      return startAt to startAt + (Zones.wallMinutes(event.end) - Zones.wallMinutes(event.start)) * 60_000
    }
    return startAt to Zones.toEpoch(event.end, event.timeZone)
  }

  /** An event's rule ready for [Recurrence.expand]; null when it doesn't repeat (or its rule can't be read: then only the first counts). */
  private fun ruleOf(event: EventTime, rrule: String?): Rule? =
    rrule?.let(Recurrence::parse)?.let { Recurrence.local(it, if (event.allDay) null else event.timeZone) }

  /** The key of the occurrence on [day]. */
  private fun keyOn(event: EventTime, day: Long) = Zones.isoDay(day) + if (event.allDay) "" else event.start.drop(10)

  /**
   * The occurrences that touch [from, to) (epoch ms, Long.MIN_VALUE and MAX_VALUE for no bound), sorted, at most [limit].
   * [replacing] holds the rows that replace an occurrence, each with its `originalStart` and its own time. [allDayZone] is
   * where the midnights of all-day events are: the phone's zone. Every replacing row in the window is given, unless its
   * occurrence is in [exdates].
   */
  fun <R> of(
    event: EventTime,
    rrule: String?,
    exdates: Collection<String>,
    replacing: List<Replacing<R>>,
    from: Long,
    to: Long,
    allDayZone: String,
    limit: Int = 5000,
  ): List<EventOccurrence<R>> {
    val out = ArrayList<EventOccurrence<R>>()
    fun add(start: String, time: EventTime, row: R?) {
      val (startAt, endAt) = times(time, allDayZone)
      if (startAt < to && (endAt > from || startAt >= from)) out += EventOccurrence(start, startAt, endAt, row)
    }
    fun key(start: String) = if (event.allDay) start.take(10) else start
    val gone = exdates.mapTo(HashSet(), ::key)
    for (r in replacing) if (key(r.originalStart) !in gone) add(key(r.originalStart), r.time, r.row)
    val wanted = limit.toLong() + out.size
    replacing.mapTo(gone) { key(it.originalStart) }

    val length = Zones.wallMinutes(event.end) - Zones.wallMinutes(event.start)
    // A day more on both sides covers every zone's distance from UTC.
    val fromDay = Math.floorDiv(from, DAY) - (length + 1439) / 1440 - 1
    val toDay = Math.floorDiv(to, DAY) + 2
    val days = ruleOf(event, rrule)?.let { Recurrence.expand(it, event.start, fromDay, toDay) } ?: sequenceOf(Zones.dayOf(event.start))
    for (day in days) {
      val start = keyOn(event, day)
      if (start in gone) continue
      val end = Zones.wallMinutes(start) + length
      add(start, event.copy(start = start, end = if (event.allDay) Zones.isoDay(end / 1440) else Zones.wallText(end)), null)
      if (out.size >= wanted) break
    }
    return out.sortedWith(compareBy({ it.startAt }, { it.start })).take(limit)
  }

  /** A row that replaces the occurrence that started at [originalStart] (in the series' form and zone). */
  data class Replacing<R>(val originalStart: String, val time: EventTime, val row: R)

  /** Does the series have an occurrence that starts at [start] (in its own form)? Exdates are not looked at. */
  fun isOccurrence(event: EventTime, rrule: String?, start: String): Boolean {
    if (start.length != (if (event.allDay) 10 else 16) || start.drop(10) != event.start.drop(10)) return false
    val day = Zones.dayOf(start)
    val rule = ruleOf(event, rrule) ?: return day == Zones.dayOf(event.start)
    return Recurrence.expand(rule, event.start, day, day + 1).any()
  }

  /**
   * "This and the following": the rule that ends the series before the occurrence that starts at [start], and the rule of
   * the new series that starts there. Null when there is no such occurrence, or it is the first (that is the whole series).
   */
  fun split(event: EventTime, rrule: String?, start: String): SplitRule? {
    val rule = ruleOf(event, rrule) ?: return null
    if (!isOccurrence(event, rrule, start)) return null
    var previous: Long? = null
    var count = 0
    for (day in Recurrence.expand(rule, event.start, to = Zones.dayOf(start))) {
      previous = day
      count++
    }
    val end = previous ?: return null
    // What the rule left to its first day has to be said: the new series may start on another (28 February for the 29th).
    val first = Cal.fromDayNumber(rule.calendar, Zones.dayOf(event.start))
    var after = rule.copy(count = rule.count?.minus(count))
    if (rule.byDay.isEmpty() && rule.byMonthDay.isEmpty() && (rule.freq == Freq.MONTHLY || rule.freq == Freq.YEARLY)) {
      after = after.copy(byMonthDay = listOf(first.d), byMonth = if (rule.freq == Freq.YEARLY && rule.byMonth.isEmpty()) listOf(first.m) else rule.byMonth)
    }
    return SplitRule(Recurrence.format(rule.copy(count = null, until = keyOn(event, end))), Recurrence.format(after))
  }
}

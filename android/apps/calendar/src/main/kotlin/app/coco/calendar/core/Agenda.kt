package app.coco.calendar.core

import app.coco.core.calendar.Cal
import app.coco.core.calendar.Occurrences
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Zones

private const val DAY = 86_400_000L
private const val MINUTE = 60_000L

/** One time an event happens, as the views and the alerts see it. */
data class Occurrence(
  /** The row to show: the event, or the row that replaces this occurrence of a series. */
  val event: Event,
  /** The repeating event this is one of, null for a single one. */
  val series: Event?,
  val calendar: EventCalendar,
  /** Which occurrence it is: its start in the series' form and zone, also when it was moved. */
  val start: String,
  /** When it is, epoch ms. All-day: midnight to midnight on this phone. */
  val startAt: Long,
  val endAt: Long,
  /** The day numbers (core:calendar) it touches on this phone, both inclusive. */
  val firstDay: Long,
  val lastDay: Long,
  /** How it looks in the month; null when it isn't there. */
  val mark: Mark? = null,
) {
  /** What to pass to the repository, with [start], to change it. */
  val eventId get() = series?.id ?: event.id
  val color get() = event.color ?: calendar.color
  val allDay get() = event.allDay

  /** With a birthday's age: "Sara · turns 30". */
  val title: String get() = titleOn(event, firstDay)
}

/** An event's title on a day; a yearly date of a person whose year is known says how many years it is, counted in the date's own calendar. */
fun titleOn(event: Event, day: Long): String {
  val person = event.person ?: return event.title
  val years = Cal.fromDayNumber(person.dateCalendar, day).y - (person.year ?: return event.title)
  return when {
    years < 1 -> event.title
    person.kind == "birthday" -> "${event.title} · turns $years"
    else -> "${event.title} · $years year${if (years == 1) "" else "s"}"
  }
}

/** When an alert of an event that starts at [startAt] goes off. All-day events count on the wall clock, so 09:00 stays 09:00 on a day the clock changes. */
fun Alert.timeFor(allDay: Boolean, startAt: Long, zone: String): Long =
  if (allDay) Zones.toEpoch(Zones.wallText(Zones.wallMinutes(Zones.toLocal(startAt, zone).take(10)) - before), zone) else startAt - before * MINUTE

/**
 * The occurrences of a [Snapshot]'s visible calendars, for one time zone; for the alerts also those of hidden birthdays.
 * Building it sorts every event once; after that
 * a month looks only at what can be in it, and a range asked for again is remembered. Heavy: use it off the main thread
 * (the repository's `agenda` does). Thread-safe.
 */
class Agenda(val snapshot: Snapshot, val zone: String) {
  /** Something with one fixed time: a single event, or a row replacing an occurrence of [series]. */
  private class Single(val event: Event, val series: Event?, val start: String, val startAt: Long, val endAt: Long)

  /** A repeating event; [without] are the occurrences that are gone or replaced, [lastEnd] is when it is surely over. */
  private class Series(val event: Event, val without: Set<String>, val firstStart: Long, val lastEnd: Long)

  /** Sorted by start. The few long ones are apart, so a window only has to look [LONG] back. */
  private val singles: List<Single>
  private val longSingles: List<Single>
  private val series: List<Series>

  init {
    val times = ArrayList<Single>()
    val repeating = ArrayList<Series>()
    val rows = snapshot.events.values.filter(snapshot::isReplacing).groupBy { it.seriesId }
    for (e in snapshot.events.values) {
      if (snapshot.isReplacing(e) || e.status == EventStatus.CANCELLED) continue
      // A row whose times can't be read is left out; it must not take the calendar down.
      runCatching {
        val (startAt, endAt) = Occurrences.times(e.time, zone)
        val own = if (e.repeats) rows[e.id].orEmpty() else emptyList()
        if (!e.repeats) {
          if (snapshot.canRing(e)) times += Single(e, null, e.start, startAt, endAt)
        } else {
          val gone = e.exdates.mapTo(HashSet()) { key(e, it) }
          for (row in own) {
            val start = key(e, row.originalStart ?: continue)
            if (start in gone || row.status == EventStatus.CANCELLED || !snapshot.canRing(row)) continue
            runCatching { Occurrences.times(row.time, zone) }.onSuccess { (from, to) -> times += Single(row, e, start, from, to) }
          }
          own.mapNotNullTo(gone) { row -> row.originalStart?.let { key(e, it) } }
          if (snapshot.canRing(e)) repeating += Series(e, gone, startAt, lastEnd(e, endAt - startAt))
        }
      }
    }
    val (long, short) = times.sortedBy { it.startAt }.partition { it.endAt - it.startAt > LONG }
    singles = short
    longSingles = long
    series = repeating
  }

  private fun key(series: Event, start: String) = if (series.allDay) start.take(10) else start

  /** A bound on when a series is over: exact enough to skip those that ended long ago. */
  private fun lastEnd(e: Event, length: Long): Long {
    val rule = Recurrence.parse(e.rrule!!)?.let { Recurrence.local(it, if (e.allDay) null else e.timeZone) } ?: return Zones.toEpoch(e.start, "UTC") + length + 2 * DAY
    val count = rule.count
    val until = rule.until
    val last = when {
      until != null -> maxOf(Zones.dayOf(until), Zones.dayOf(e.start))
      // Counted out only when that is quick.
      count != null && count <= 1000 -> Recurrence.expand(rule, e.start).last()
      else -> return Long.MAX_VALUE
    }
    return last * DAY + length + 3 * DAY
  }

  private val remembered = object : LinkedHashMap<Pair<Long, Long>, List<Occurrence>>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<Pair<Long, Long>, List<Occurrence>>) = size > 24
  }

  /** What touches [from, to) (epoch ms), the same event once, in order of time with all-day events first. */
  fun between(from: Long, to: Long): List<Occurrence> = ringingBetween(from, to).let { all -> if (all.all { it.calendar.visible }) all else all.filter { it.calendar.visible } }

  /** [between], and what rings although its calendar is hidden ([Snapshot.canRing]). */
  fun ringingBetween(from: Long, to: Long): List<Occurrence> {
    synchronized(remembered) { remembered[from to to] }?.let { return it }
    val found = compute(from, to)
    synchronized(remembered) { remembered[from to to] = found }
    return found
  }

  /** What is on each of these days ([days] as day numbers), the days without anything left out. */
  fun days(days: LongRange): Map<Long, List<Occurrence>> {
    val out = java.util.TreeMap<Long, MutableList<Occurrence>>()
    for (o in between(dayStart(days.first), dayStart(days.last + 1))) {
      for (day in maxOf(o.firstDay, days.first)..minOf(o.lastDay, days.last)) out.getOrPut(day) { ArrayList() }.add(o)
    }
    return out
  }

  /** The occurrence a link or alert names: of an event, series or replacing row [id], the one that started [at], or the next one from [now]. */
  fun find(id: String, at: String?, now: Long): Occurrence? {
    val row = snapshot.event(id) ?: return null
    val replacing = snapshot.isReplacing(row)
    val event = if (replacing) snapshot.event(row.seriesId!!) ?: return null else row
    val calendar = snapshot.calendar(row.calendarId) ?: return null
    val start = if (replacing) row.originalStart else at
    if (!event.repeats) return runCatching { single(event, calendar) }.getOrNull()
    // Hidden calendars too, and the copy that was asked for: this is about one event, not about what is shown.
    return runCatching {
      if (start != null) return@runCatching occurrenceOf(event, start)
      val rows = snapshot.replacing(event.id).filter { it.originalStart != null }.map { Occurrences.Replacing(it.originalStart!!, it.time, it) }
      fun from(time: Long, limit: Int) = Occurrences.of(event.time, event.rrule, event.exdates, rows, time, Long.MAX_VALUE, zone, limit)
        .firstOrNull { it.replacing?.status != EventStatus.CANCELLED }
      (from(now, 8) ?: from(Long.MIN_VALUE, 8))?.let { occurrenceOf(event, it.start) }
    }.getOrNull()
  }

  private fun occurrenceOf(series: Event, start: String): Occurrence? {
    val key = key(series, start)
    if (series.exdates.any { key(series, it) == key }) return null
    val row = snapshot.replacing(series.id).firstOrNull { it.originalStart != null && key(series, it.originalStart) == key }
    if (row != null) {
      val (startAt, endAt) = Occurrences.times(row.time, zone)
      return if (row.status == EventStatus.CANCELLED) null else occurrence(row, series, key, startAt, endAt)
    }
    if (!Occurrences.isOccurrence(series.time, series.rrule, key)) return null
    val at = Zones.toEpoch(key, if (series.allDay) zone else series.timeZone)
    return Occurrences.of<Event>(series.time, series.rrule, emptyList(), emptyList(), at, at + 1, zone).firstOrNull { it.start == key }
      ?.let { occurrence(series, series, key, it.startAt, it.endAt) }
  }

  private fun single(event: Event, calendar: EventCalendar): Occurrence {
    val (startAt, endAt) = Occurrences.times(event.time, zone)
    return occurrence(event, null, event.start, startAt, endAt, calendar)!!
  }

  private fun dayStart(day: Long) = Zones.toEpoch(Zones.isoDay(day), zone)

  private fun dayAt(time: Long) = Zones.dayOf(Zones.toLocal(time, zone))

  private fun occurrence(event: Event, series: Event?, start: String, startAt: Long, endAt: Long, calendar: EventCalendar? = snapshot.calendar(event.calendarId)): Occurrence? {
    val first = dayAt(startAt)
    return Occurrence(event, series, calendar ?: return null, start, startAt, endAt, first, if (endAt > startAt) maxOf(first, dayAt(endAt - 1)) else first, snapshot.markOf(event))
  }

  /** The first of [singles] that starts at [from] or later. */
  private fun firstSingle(from: Long): Int = singles.binarySearch { if (it.startAt < from) -1 else 1 }.inv()

  private fun compute(from: Long, to: Long): List<Occurrence> {
    fun touches(startAt: Long, endAt: Long) = startAt < to && (endAt > from || startAt >= from)
    val found = ArrayList<Occurrence>()
    fun add(s: Single) {
      if (touches(s.startAt, s.endAt)) occurrence(s.event, s.series, s.start, s.startAt, s.endAt)?.let(found::add)
    }
    longSingles.forEach(::add)
    var i = firstSingle(from - LONG)
    while (i < singles.size && singles[i].startAt < to) add(singles[i++])
    for (s in series) {
      if (s.firstStart >= to || s.lastEnd <= from) continue
      for (o in Occurrences.of<Event>(s.event.time, s.event.rrule, s.without, emptyList(), from, to, zone)) {
        occurrence(s.event, s.event, o.start, o.startAt, o.endAt)?.let(found::add)
      }
    }
    return once(found).sortedWith(compareBy({ it.firstDay }, { !it.allDay }, { it.startAt }, { it.endAt }, { it.title }, { it.event.id }))
  }

  /** The same event at the same time once: ours, else the one in the calendar with the lowest position. */
  private fun once(all: List<Occurrence>): Collection<Occurrence> {
    val best = LinkedHashMap<Pair<String, Long>, Occurrence>()
    for (o in all) best.merge(o.event.identity to o.startAt, o) { a, b -> minOf(a, b, PREFERRED) }
    return best.values
  }

  // ---------- Alerts ----------

  /**
   * When the next alert after [now] goes off, however far away; null when there is none. An alert of a copy that is not
   * shown counts too: looking once too often does no harm.
   */
  fun nextAlertAt(now: Long): Long? {
    var next = Long.MAX_VALUE
    fun offer(alerts: List<Alert>, allDay: Boolean, startAt: Long) {
      for (a in alerts) a.timeFor(allDay, startAt, zone).let { if (it in (now + 1)..<next) next = it }
    }
    longSingles.forEach { offer(snapshot.ringing(it.event), it.event.allDay, it.startAt) }
    var i = firstSingle(now - 2 * DAY)
    while (i < singles.size && (next == Long.MAX_VALUE || singles[i].startAt - EARLIEST < next)) singles[i++].let { offer(snapshot.ringing(it.event), it.event.allDay, it.startAt) }
    for (s in series) {
      if (s.lastEnd < now - 2 * DAY) continue
      for (alert in snapshot.ringing(s.event)) {
        // The first occurrence whose alert is still to come; the clock change of an all-day one fits in the two hours.
        val from = now + alert.before * MINUTE - 2 * 3_600_000L
        fun first(limit: Int) = Occurrences.of<Event>(s.event.time, s.event.rrule, s.without, emptyList(), from, Long.MAX_VALUE, zone, limit)
          .map { alert.timeFor(s.event.allDay, it.startAt, zone) }.firstOrNull { it > now }
        // Usually the first or second; occurrences that overlap for long need a longer look.
        (first(2) ?: first(200))?.let { next = minOf(next, it) }
      }
    }
    return next.takeIf { it != Long.MAX_VALUE }
  }

  private companion object {
    const val LONG = 14 * DAY

    /** How long before its start an event's alert can be, and a day for the clock changing. */
    const val EARLIEST = 29 * DAY

    val PREFERRED = compareBy<Occurrence>({ !it.calendar.isOwn }, { it.calendar.position }, { it.calendar.id }, { it.event.id })
  }
}

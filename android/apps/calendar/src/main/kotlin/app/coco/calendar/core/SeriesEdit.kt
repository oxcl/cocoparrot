package app.coco.calendar.core

import app.coco.core.calendar.Cal
import app.coco.core.calendar.Freq
import app.coco.core.calendar.Occurrences
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.RuleDay
import app.coco.core.calendar.Zones

/** What a change of a repeating event is for. */
enum class Scope { THIS, FOLLOWING, ALL }

/** The rows a change writes and removes; [event] is the one that now holds what was edited. */
data class EventChanges(val put: List<Event>, val delete: List<String>, val event: Event? = null)

/**
 * Changing and deleting repeating events (docs/calendar/API.md "Changing a repeating event"). Pure; the repository stores
 * the result. The caller sets `updatedAt`.
 */
object SeriesEdit {
  /**
   * [edited] is the occurrence that starts at [occurrence] (in the series' form) as the person wants it: its own times, and
   * the series' `rrule` unless that was changed. [rows] are the series' replacing rows. Null: there is no such occurrence.
   *
   * For more than this one, what counts is what the person changed in the occurrence as it was shown (its replacing row,
   * else the series at that time): that is done to the series, and everything else stays the series' own.
   */
  fun update(series: Event, rows: List<Event>, edited: Event, scope: Scope, occurrence: String, now: Long, newId: () -> String): EventChanges? {
    val row = rows.firstOrNull { it.originalStart == occurrence }
    if (row == null && !exists(series, occurrence)) return null
    return when (scope) {
      Scope.THIS -> one(series, row, edited, occurrence, now, newId)
      Scope.FOLLOWING -> following(series, rows, edited, occurrence, now, newId) ?: all(series, rows, row, edited, occurrence)
      Scope.ALL -> all(series, rows, row, edited, occurrence)
    }
  }

  fun delete(series: Event, rows: List<Event>, scope: Scope, occurrence: String): EventChanges? {
    val row = rows.firstOrNull { it.originalStart == occurrence }
    if (scope == Scope.ALL) return EventChanges(emptyList(), rows.map { it.id } + series.id)
    if (row == null && !exists(series, occurrence)) return null
    if (scope == Scope.THIS) return EventChanges(listOf(series.copy(exdates = (series.exdates + occurrence).distinct().sorted())), listOfNotNull(row?.id))
    val split = Occurrences.split(series.time, series.rrule, occurrence) ?: return delete(series, rows, Scope.ALL, occurrence)
    return EventChanges(listOf(endedBefore(series, split.before, occurrence)), rows.filter { it.originalStart!! >= occurrence }.map { it.id })
  }

  private fun exists(series: Event, start: String) = start !in series.exdates && Occurrences.isOccurrence(series.time, series.rrule, start)

  private fun endedBefore(series: Event, rrule: String, occurrence: String) = series.copy(rrule = rrule, exdates = series.exdates.filter { it < occurrence })

  private fun one(series: Event, row: Event?, edited: Event, occurrence: String, now: Long, newId: () -> String): EventChanges {
    val new = replacing(series, row?.id ?: newId(), edited, occurrence, row?.createdAt ?: now)
    return EventChanges(listOf(new), emptyList(), new)
  }

  private fun replacing(series: Event, id: String, edited: Event, occurrence: String, createdAt: Long) = edited.copy(
    id = id, uid = series.uid, calendarId = series.calendarId, seriesId = series.id, originalStart = occurrence,
    rrule = null, exdates = emptyList(), createdAt = createdAt,
  )

  /** Null when [occurrence] is the first: that is the whole series. */
  private fun following(series: Event, rows: List<Event>, edited: Event, occurrence: String, now: Long, newId: () -> String): EventChanges? {
    val split = Occurrences.split(series.time, series.rrule, occurrence) ?: return null
    val row = rows.firstOrNull { it.originalStart == occurrence }
    val id = newId()
    val base = at(series, occurrence).copy(id = id, uid = id, exdates = series.exdates.filter { it > occurrence }, sequence = 0, createdAt = now)
    val changed = changed(base, shown(series, row, occurrence), edited)
    val kept = edited.rrule == series.rrule
    val along = if (kept) movedAlong(base, changed) else { start -> start }
    val new = changed.copy(rrule = if (kept) movedRule(split.after, occurrence, changed.start) else edited.rrule, exdates = changed.exdates.map(along)).tidy()
    val theirs = rows.filter { it.originalStart!! >= occurrence }.map { it.copy(originalStart = along(it.originalStart!!)) }
    val (stay, gone) = theirs.partition { matches(new, it) }
    val moved = stay.map {
      // What was just written also holds for the occurrence it was written on.
      if (it.id == row?.id) replacing(new, it.id, edited, it.originalStart!!, it.createdAt)
      else it.copy(seriesId = id, uid = id, calendarId = new.calendarId)
    }
    return EventChanges(listOf(endedBefore(series, split.before, occurrence), new) + moved, gone.map { it.id }, new)
  }

  private fun all(series: Event, rows: List<Event>, row: Event?, edited: Event, occurrence: String): EventChanges {
    val changed = changed(series, shown(series, row, occurrence), edited)
    // The series moves as far as the occurrence did, also when it stops repeating: what is left is its first one.
    val kept = edited.rrule == series.rrule
    val along = if (kept) movedAlong(series, changed) else { start -> start }
    val new = changed.copy(rrule = if (kept) movedRule(series.rrule!!, series.start, changed.start) else edited.rrule, exdates = changed.exdates.map(along)).tidy()
    val (stay, gone) = rows.map { it.copy(originalStart = along(it.originalStart!!)) }.partition { matches(new, it) }
    return EventChanges(
      listOf(new) + stay.mapNotNull {
        if (it.id == row?.id) replacing(new, it.id, edited, it.originalStart!!, it.createdAt)
        else it.copy(calendarId = new.calendarId).takeIf { moved -> moved !in rows }
      },
      gone.map { it.id },
      new,
    )
  }

  /** The series as its occurrence on [start] has it. */
  private fun at(series: Event, start: String): Event {
    val end = Zones.wallMinutes(start) + length(series)
    return series.copy(start = start, end = if (series.allDay) Zones.isoDay(end / 1440) else Zones.wallText(end))
  }

  /** The occurrence as the editor showed it (`Draft.of`). */
  private fun shown(series: Event, row: Event?, occurrence: String) = row?.copy(rrule = series.rrule) ?: at(series, occurrence)

  private fun length(e: Event) = Zones.wallMinutes(e.end) - Zones.wallMinutes(e.start)

  /**
   * [base] (the series, or what goes on from the occurrence) with what the person did: the fields in which [edited] differs
   * from [shown]. The rule is the caller's. The day, the clock time and the length are judged separately; changing all day
   * changes all of them.
   */
  private fun changed(base: Event, shown: Event, edited: Event): Event {
    fun <T> pick(field: (Event) -> T): T = field(if (field(edited) != field(shown)) edited else base)
    val switched = edited.allDay != shown.allDay
    val allDay = if (switched) edited.allDay else base.allDay
    // A replaced occurrence may be all day where its series isn't: then only its day says something about the series.
    val sameForm = edited.allDay == allDay
    val day = Zones.dayOf(base.start) + Zones.dayOf(edited.start) - Zones.dayOf(shown.start)
    // A day moved alone keeps the series' own clock time.
    val typed = sameForm && (switched || edited.start.drop(11) != shown.start.drop(11))
    val start = Zones.isoDay(day) + if (allDay) "" else (if (typed) edited else base).start.drop(10)
    val length = length(if (sameForm && (switched || length(edited) != length(shown))) edited else base)
    val end = Zones.wallMinutes(start) + length
    return base.copy(
      allDay = allDay, start = start, end = if (allDay) Zones.isoDay(end / 1440) else Zones.wallText(end),
      calendarId = pick { it.calendarId }, title = pick { it.title }, location = pick { it.location }, notes = pick { it.notes },
      url = pick { it.url }, timeZone = pick { it.timeZone }, color = pick { it.color }, alerts = pick { it.alerts },
      status = pick { it.status }, busy = pick { it.busy }, organizer = pick { it.organizer }, attendees = pick { it.attendees },
      response = pick { it.response },
    )
  }

  private fun matches(series: Event, row: Event) = series.repeats && row.originalStart!! !in series.exdates && Occurrences.isOccurrence(series.time, series.rrule, row.originalStart)

  /** As the server stores it: UNTIL in the event's own form (a date for all day), and only exdates that name an occurrence. */
  private fun Event.tidy(): Event {
    val rule = rrule?.let { text -> Recurrence.parse(text)?.let { Recurrence.format(Recurrence.local(it, if (allDay) null else timeZone)) } ?: text }
    val new = copy(rrule = rule)
    return new.copy(exdates = if (rule == null) emptyList() else exdates.filter { Occurrences.isOccurrence(new.time, rule, it) })
  }

  /** Does every occurrence move by as many days as the start? Not where the rule names weekdays of a month. */
  private fun movesByDays(rrule: String, start: String): Boolean {
    val rule = Recurrence.parse(rrule) ?: return false
    if (rule.freq == Freq.WEEKLY) return true
    return rule.byDay.isEmpty() && (rule.byMonthDay.isEmpty() || rule.byMonthDay == listOf(Cal.fromDayNumber(rule.calendar, Zones.dayOf(start)).d))
  }

  /**
   * The starts of a series' occurrences (`exdates`, `originalStart`) after it went from [from] to [to]: moved along by as
   * many days when the clock time stays and the rule moves as a whole, else as they were (and they are dropped).
   */
  private fun movedAlong(from: Event, to: Event): (String) -> String {
    val stays = from.allDay != to.allDay || from.start.drop(11) != to.start.drop(11) || !movesByDays(from.rrule!!, from.start)
    val days = Zones.dayOf(if (stays) from.start else to.start) - Zones.dayOf(from.start)
    return { Zones.isoDay(Zones.dayOf(it) + days) + it.drop(10) }
  }

  /**
   * The rule of a series whose day went from [from] to [to]: "every Monday" moved to a Tuesday is every Tuesday, "on the
   * 15th" is on the 16th. The server does the same (`movedRule` in workers/calendar).
   */
  internal fun movedRule(rrule: String, from: String, to: String): String {
    val rule = Recurrence.parse(rrule) ?: return rrule
    val (a, b) = Zones.dayOf(from) to Zones.dayOf(to)
    if (a == b) return rrule
    fun moved(day: Int) = Math.floorMod(day + b - a, 7L).toInt()
    if (rule.freq == Freq.WEEKLY) {
      // Where weeks are skipped, what counts as one week has to move too, or the days fall into different weeks.
      val wkst = if (rule.interval > 1 && rule.byDay.size > 1) moved(rule.wkst) else rule.wkst
      return Recurrence.format(rule.copy(wkst = wkst, byDay = rule.byDay.map { it.copy(day = moved(it.day)) }.sortedBy { it.day }))
    }
    // Only where the rule names the very day it started on; "the 1st and the 15th" is left alone.
    val was = Cal.fromDayNumber(rule.calendar, a)
    val now = Cal.fromDayNumber(rule.calendar, b)
    val day = rule.byDay.singleOrNull()
    val nth = (now.d + 6) / 7
    val last = nth == 5 || day?.n == -1 && now.d + 7 > Cal.daysInMonth(rule.calendar, now.y, now.m)
    val inMonth = rule.freq == Freq.MONTHLY || rule.freq == Freq.YEARLY && rule.byMonth.size == 1
    return Recurrence.format(
      rule.copy(
        byMonth = if (rule.byMonth == listOf(was.m)) listOf(now.m) else rule.byMonth,
        byMonthDay = if (rule.byMonthDay == listOf(was.d)) listOf(now.d) else rule.byMonthDay,
        byDay = if (inMonth && day != null && day.n != 0 && day.day == Cal.weekday(a)) listOf(RuleDay(Cal.weekday(b), if (last) -1 else nth)) else rule.byDay,
      ),
    )
  }
}

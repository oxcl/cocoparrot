package app.coco.calendar.core

import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Freq
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Rule
import app.coco.core.calendar.RuleDay
import app.coco.core.calendar.Skip
import app.coco.core.calendar.Zones

/** Which day of the month or year a rule names, said by the start: "the 15th", "the 3rd Tuesday", "the last Tuesday". */
enum class DayMode { DAY, WEEKDAY, LAST_WEEKDAY }

/** The custom repeat editor's choices, and the rule they make for an event starting on a given day. */
data class RepeatForm(
  val freq: Freq = Freq.WEEKLY,
  val interval: Int = 1,
  /** Counts the months and years, for monthly and yearly rules. */
  val calendar: Calendar = Calendar.Gregorian,
  /** Monday = 0, for weekly rules; empty is the start's own weekday. */
  val weekdays: Set<Int> = emptySet(),
  val dayMode: DayMode = DayMode.DAY,
  /** Ends on this day (included); null with a null [count] is never. */
  val until: Long? = null,
  val count: Int? = null,
) {
  private val byMonths get() = freq == Freq.MONTHLY || freq == Freq.YEARLY

  fun rrule(start: String): String {
    val day = Zones.dayOf(start)
    val cal = if (byMonths) calendar else Calendar.Gregorian
    val date = Cal.fromDayNumber(cal, day)
    var rule = Rule(freq, interval = interval.coerceAtLeast(1), calendar = cal, count = count, until = if (count == null) until?.let(Zones::isoDay) else null)
    if (freq == Freq.WEEKLY) rule = rule.copy(byDay = weekdays.ifEmpty { setOf(Cal.weekday(day)) }.sorted().map { RuleDay(it) })
    if (byMonths) {
      if (freq == Freq.YEARLY) rule = rule.copy(byMonth = listOf(date.m))
      rule = when (dayMode) {
        // A day some months don't have falls back to the month's last one.
        DayMode.DAY -> rule.copy(byMonthDay = listOf(date.d), skip = if (date.d > shortest(cal, if (freq == Freq.YEARLY) date.m else null)) Skip.Backward else Skip.Omit)
        DayMode.WEEKDAY -> rule.copy(byDay = listOf(RuleDay(Cal.weekday(day), minOf((date.d + 6) / 7, 4))))
        DayMode.LAST_WEEKDAY -> rule.copy(byDay = listOf(RuleDay(Cal.weekday(day), -1)))
      }
    }
    return Recurrence.format(rule)
  }

  private fun shortest(cal: Calendar, month: Int?): Int = when {
    month == null -> if (cal == Calendar.Jalali) 29 else 28
    else -> Cal.daysInMonth(cal, if (cal == Calendar.Jalali) 1404 else 2025, month)
  }

  companion object {
    /** The form as near to [rrule] as it can say; a new weekly one without a rule. */
    fun of(rrule: String?, start: String): RepeatForm {
      val rule = rrule?.let(Recurrence::parse) ?: return RepeatForm(weekdays = setOf(Cal.weekday(Zones.dayOf(start))))
      val nth = rule.byDay.singleOrNull()?.n ?: 0
      return RepeatForm(
        freq = rule.freq,
        interval = rule.interval,
        calendar = rule.calendar,
        weekdays = if (rule.freq == Freq.WEEKLY) rule.byDay.map { it.day }.toSet().ifEmpty { setOf(Cal.weekday(Zones.dayOf(start))) } else emptySet(),
        dayMode = when {
          nth < 0 -> DayMode.LAST_WEEKDAY
          nth > 0 -> DayMode.WEEKDAY
          else -> DayMode.DAY
        },
        until = rule.until?.let(Zones::dayOf),
        count = rule.count,
      )
    }
  }
}

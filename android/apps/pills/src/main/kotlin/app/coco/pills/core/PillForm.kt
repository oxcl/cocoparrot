package app.coco.pills.core

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.util.UUID
import kotlin.math.ceil

/** The steps of adding or changing a pill, in order. [group] steps are changed together from the review. */
enum class Step(val title: String, val group: Int) {
  WHAT("What is it?", 0),
  DOSE("How much each time?", 1),
  FREQUENCY("How often?", 2),
  WHEN("When?", 2),
  SUPPLY("How many do you have?", 3),
  REMINDER("How should it remind you?", 4),
  REVIEW("Check and save", 5),
}

/** How a pill comes round. */
enum class Frequency { DAILY, REPEAT, HOURS }

/**
 * What the pill form holds while it is being filled in: texts, as typed. [problem] says what is wrong with a step
 * (in plain words), [toPill] makes the pill once nothing is wrong.
 */
@Serializable
data class PillForm(
  val name: String = "",
  val strength: String = "",
  val form: String = "tablet",
  val doseAmount: String = "1",
  val doseUnit: String = "tablet",
  val color: String = COLORS.first(),
  val icon: String = defaultIcon("tablet"),
  val notes: String = "",
  val frequency: Frequency = Frequency.DAILY,
  /** For [Frequency.REPEAT]: every [every] [unit] (`day`, `week`, `month`). */
  val every: String = "2",
  val unit: String = "day",
  val times: List<String> = listOf("08:00"),
  /** For [Frequency.REPEAT] on a new pill: the first dose is tomorrow, not today. */
  val startTomorrow: Boolean = false,
  val intervalEvery: String = "8",
  /** `hours` or `minutes`. */
  val intervalUnit: String = "hours",
  val intervalFrom: String = "taken",
  /** `HH:MM` of the first dose (today, or tomorrow if it has passed); empty = now (or as it was). */
  val firstAt: String = "",
  /** The stock a new pill starts with. */
  val stock: String = "",
  val ongoing: Boolean = true,
  val threshold: String = "",
  val rule: AlarmRule = AlarmRule(AlarmStyle.ALARM),
  val nightAlarm: Boolean = false,
  val missedAfterMin: String = "120",
) {
  /** A pill ready to save, and the stock a new pill starts with; or what is wrong. */
  sealed interface Result {
    /** [takeFirstNow]: the first dose is taken now, so it is recorded as taken and the next one comes an interval later. */
    data class Ok(val pill: Pill, val startStock: Double, val takeFirstNow: Boolean) : Result
    data class Error(val message: String) : Result
  }

  private fun number(s: String) = s.trim().replace(',', '.').toDoubleOrNull()

  private fun whole(s: String, lo: Int, hi: Int) = s.trim().toIntOrNull()?.takeIf { it in lo..hi }

  val dose: Double? get() = number(doseAmount)?.takeIf { it > 0 }

  private val intervalMinutes: Int? get() = intervalEvery.trim().toIntOrNull()?.takeIf { it > 0 }?.let { if (intervalUnit == "minutes") it else it * 60 }

  /** What is wrong with [step], or null. [existing]: the pill being changed (it has its stock already). */
  fun problem(step: Step, existing: Pill?): String? = when (step) {
    Step.WHAT -> when {
      name.isBlank() -> "Give the pill a name"
      doseUnit.isBlank() -> "Say what one dose is (scoop, patch, puff…)"
      else -> null
    }
    Step.DOSE -> if (dose == null) "One dose must be more than 0" else null
    Step.FREQUENCY -> if (frequency == Frequency.REPEAT && whole(every, 1, 365) == null) "Every how many days, weeks or months? (1–365)" else null
    Step.WHEN -> when {
      frequency == Frequency.HOURS -> when {
        intervalMinutes?.let { it in 5..7 * 24 * 60 } != true -> "The time between doses must be 5 minutes to 7 days"
        firstAt.isNotBlank() && parseClock(firstAt) == null -> "The first dose time must be like 08:30"
        else -> null
      }
      times.isEmpty() -> "Pick at least one time of day"
      times.size > 12 -> "At most 12 times a day"
      else -> null
    }
    Step.SUPPLY -> {
      val stockNow = number(stock)
      when {
        existing == null && (stockNow == null || stockNow < 0) -> "How many are there now? (0 or more)"
        existing == null && !ongoing && stockNow!! <= 0 -> "A pill you take for a while needs some stock: it ends when it runs out"
        ongoing && number(threshold)?.let { it >= 0 } != true -> "Say at how many left to remind you to buy more"
        else -> null
      }
    }
    Step.REMINDER -> if (whole(missedAfterMin, 1, 1440) == null) "Missed after must be 1–1440 minutes" else null
    Step.REVIEW -> null
  }

  /** The first step with something wrong. */
  fun firstProblem(existing: Pill?): Pair<Step, String>? = Step.entries.firstNotNullOfOrNull { s -> problem(s, existing)?.let { s to it } }

  /** [existing]: the pill being edited (its id, schedule start and first dose are kept when nothing changed). */
  fun toPill(existing: Pill?, zone: ZoneId, now: Long): Result {
    firstProblem(existing)?.let { return Result.Error(it.second) }
    val pill = Pill(
      id = existing?.id ?: UUID.randomUUID().toString(),
      name = name.trim(),
      strength = strength.trim(),
      form = if (form in FORMS) form else "tablet",
      doseAmount = dose!!,
      doseUnit = doseUnit.trim(),
      color = color,
      icon = icon,
      notes = notes.trim(),
      schedule = schedule(existing, zone, now),
      startAt = existing?.startAt ?: now,
      reminder = reminderName(rule.style),
      nightAlarm = nightAlarm && rule.style != AlarmStyle.ALARM,
      snoozeMin = rule.snoozeMin,
      nagEveryMin = rule.nagEveryMin,
      nagMax = rule.nagMax,
      missedAfterMin = whole(missedAfterMin, 1, 1440)!!,
      restockThreshold = if (ongoing) number(threshold) else null,
      archivedAt = existing?.archivedAt,
      updatedAt = now,
    )
    return Result.Ok(pill, if (existing == null) number(stock)!! else 0.0, takesFirstNow(existing))
  }

  /** A new pill every few hours, started with "I take the first one now": that dose is taken, the next is an interval away. */
  fun takesFirstNow(existing: Pill?): Boolean = frequency == Frequency.HOURS && existing == null && firstAt.isBlank()

  /** The schedule this form describes; only when nothing is wrong with the steps before the review. */
  private fun schedule(existing: Pill?, zone: ZoneId, now: Long): Schedule {
    if (frequency == Frequency.HOURS) {
      val old = existing?.schedule as? Schedule.Interval
      val first = when {
        firstAt.isNotBlank() -> {
          val (hh, mm) = parseClock(firstAt)!!
          val today = Timetable.zoned(Timetable.localDate(now, zone), hh, mm, zone)
          if (today >= now) today else Timetable.zoned(Timetable.localDate(now, zone).plusDays(1), hh, mm, zone)
        }
        old != null -> old.first
        else -> now
      }
      return Schedule.Interval(intervalMinutes!!, if (intervalFrom == "clock") "clock" else "taken", first)
    }
    val n = if (frequency == Frequency.DAILY) 1 else whole(every, 1, 365)!!
    val u = if (frequency == Frequency.DAILY) "day" else if (unit == "week" || unit == "month") unit else "day"
    val old = existing?.schedule as? Schedule.Calendar
    val first = Timetable.localDate(now, zone).let { if (startTomorrow) it.plusDays(1) else it }
    val start = if (old != null && old.every == n && old.unit == u) old.start else first.toString()
    return Schedule.Calendar(n, u, times.distinct().sorted(), start)
  }

  /** The next [count] doses from [now], to show what the schedule means. Empty while the schedule has a problem. */
  fun upcoming(existing: Pill?, zone: ZoneId, now: Long, count: Int = 3): List<Long> {
    if (problem(Step.FREQUENCY, existing) != null || problem(Step.WHEN, existing) != null) return emptyList()
    val schedule = schedule(existing, zone, now)
    if (takesFirstNow(existing) && schedule is Schedule.Interval) {
      val step = schedule.everyMinutes * 60_000L
      return List(if (schedule.from == "clock") count else 1) { now + step * (it + 1) }
    }
    val pill = Pill(id = "preview", name = "preview", schedule = schedule, startAt = now, updatedAt = now)
    return Timetable.occurrences(pill, emptyMap(), zone, now, now, now + 400 * 86_400_000L)
      .filter { it.state == State.DUE || it.state == State.UPCOMING }.take(count).map { it.dueAt }
  }

  /** The schedule in words ("Every day at 08:00"), or null while it has a problem. */
  fun describeSchedule(existing: Pill?, zone: ZoneId, now: Long): String? =
    if (problem(Step.FREQUENCY, existing) != null || problem(Step.WHEN, existing) != null) null else Timetable.describe(schedule(existing, zone, now))

  /** How much is taken a day on average, or null while the schedule or dose is not valid. */
  fun perDay(): Double? {
    val amount = dose ?: return null
    return when (frequency) {
      Frequency.HOURS -> intervalMinutes?.let { 1440.0 / it * amount }
      Frequency.DAILY -> times.size * amount
      Frequency.REPEAT -> whole(every, 1, 365)?.let { n -> times.size * amount / (n * (when (unit) { "week" -> 7 else -> if (unit == "month") 30 else 1 })) }
    }
  }

  /** How long [count] of them last at this dose: "about 12 days"; null when that can't be said. */
  fun daysOf(count: Double?): String? {
    val perDay = perDay() ?: return null
    if (count == null || count <= 0) return null
    val days = (count / perDay).toLong()
    return if (days < 1) "less than a day" else "about $days day${if (days == 1L) "" else "s"}"
  }

  /** About a week's worth, at least 1: the level to remind about restocking at. */
  fun suggestedThreshold(): Double = perDay()?.let { maxOf(1.0, ceil(it * 7)) } ?: 10.0

  /** [form] chosen: the unit (named by the person only for `other`) and a usual amount follow it. */
  fun withForm(form: String): PillForm {
    val (oldUnit, oldAmount) = defaults(this.form)
    val (newUnit, newAmount) = defaults(form)
    return copy(
      form = form,
      icon = if (icon == defaultIcon(this.form)) defaultIcon(form) else icon,
      doseUnit = if (form == "other" && this.form == "other") doseUnit else newUnit,
      doseAmount = if (doseAmount == oldAmount && doseUnit == oldUnit) newAmount else doseAmount,
    )
  }

  companion object {
    /** The icons to choose from. */
    val ICONS = listOf("💊", "💉", "🧴", "💧", "🧪", "🩹", "🌿", "🍊", "🦴", "❤️", "🧠", "👁️", "🦷", "🩸", "☀️", "🌙", "⚡", "🛡️")

    /** The icon a new pill of this [form] starts with. */
    fun defaultIcon(form: String) = when (form) { "liquid" -> "🧴"; "drops" -> "💧"; "sachet" -> "🧪"; "injection" -> "💉"; else -> "💊" }

    /** The colours to choose from. */
    val COLORS = listOf("#3a7bd5", "#2f9e8f", "#d9467a", "#e0892b", "#8e5bd0", "#c8453c", "#6b8e23", "#5f6b7a")

    /** Times of day to pick from with one tap. */
    val TIME_PRESETS = listOf("Morning" to "08:00", "Noon" to "12:00", "Afternoon" to "16:00", "Evening" to "20:00", "Bedtime" to "22:00")

    /** The unit and amount of one dose that is usual for a [form]. */
    fun defaults(form: String): Pair<String, String> = when (form) {
      "capsule" -> "capsule" to "1"
      "liquid" -> "ml" to "5"
      "drops" -> "drops" to "2"
      "sachet" -> "sachet" to "1"
      "injection" -> "injection" to "1"
      "other" -> "dose" to "1"
      else -> "tablet" to "1"
    }

    /** How much one tap on + or − changes a dose. */
    fun amountStep(form: String): Double = if (form == "tablet" || form == "liquid") 0.5 else 1.0

    fun parseClock(s: String): Pair<Int, Int>? {
      val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(s.trim()) ?: return null
      val hh = m.groupValues[1].toInt()
      val mm = m.groupValues[2].toInt()
      return if (hh in 0..23 && mm in 0..59) hh to mm else null
    }

    fun clock(hh: Int, mm: Int) = "%02d:%02d".format(hh, mm)

    /** The form of an existing pill. */
    fun of(p: Pill): PillForm {
      val base = PillForm(
        name = p.name, strength = p.strength, form = p.form, doseAmount = formatAmount(p.doseAmount), doseUnit = p.doseUnit, color = p.color, icon = p.icon, notes = p.notes,
        ongoing = p.restockThreshold != null, threshold = p.restockThreshold?.let(::formatAmount) ?: "10",
        rule = p.alarmRule, nightAlarm = p.nightAlarm, missedAfterMin = p.missedAfterMin.toString(),
      )
      return when (val s = p.schedule) {
        is Schedule.Calendar -> base.copy(frequency = if (s.every == 1 && s.unit == "day") Frequency.DAILY else Frequency.REPEAT, every = s.every.toString(), unit = s.unit, times = s.times.sorted())
        is Schedule.Interval -> {
          val hours = s.everyMinutes % 60 == 0
          base.copy(frequency = Frequency.HOURS, intervalEvery = (if (hours) s.everyMinutes / 60 else s.everyMinutes).toString(), intervalUnit = if (hours) "hours" else "minutes", intervalFrom = s.from)
        }
      }
    }
  }
}

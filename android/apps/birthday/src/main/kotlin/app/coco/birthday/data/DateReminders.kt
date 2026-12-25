package app.coco.birthday.data

import app.coco.birthday.ui.ageText
import app.coco.birthday.ui.dateText
import app.coco.birthday.ui.kindName
import app.coco.birthday.ui.plural
import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.ReminderSource
import java.time.LocalDate
import java.time.ZoneId

/**
 * What Coco Calendar on this phone rings for Birthday. [elsewhere]: Calendar gets the dates through the servers, as events
 * of its own (the same account in both apps), so that nothing is rung from here.
 */
class DateReminders(birthdays: () -> Birthdays, private val elsewhere: suspend () -> Boolean) : ReminderSource {
  private val birthdays by lazy(birthdays)

  override suspend fun reminders(now: Long): List<AppReminder> {
    birthdays.load()
    return if (elsewhere()) emptyList() else remindersFor(birthdays.people.value.orEmpty(), birthdays.times.value, now, ZoneId.systemDefault())
  }

  /** The reminders have no buttons of ours. */
  override suspend fun onAnswers(answers: List<AppAnswer>) = Unit
}

/** Further than this the list is made again long before; it is short enough to be handed over whole. */
private const val AHEAD = 60

/** Everyone on the day, starred people some days ahead too, at each of the hours. */
internal fun remindersFor(people: List<PersonDto>, times: ReminderTimes, now: Long, zone: ZoneId): List<AppReminder> = people.flatMap { p ->
  p.events.filter { it.next != null && it.daysAway <= AHEAD }.flatMap { e ->
    val day = LocalDate.parse(e.next)
    (if (p.starred && times.daysBefore > 0) listOf(times.daysBefore, 0) else listOf(0)).mapNotNull { ahead ->
      val on = day.minusDays(ahead.toLong())
      val hours = times.notifyHours.sorted().map { on.atTime(it, 0).atZone(zone).toInstant().toEpochMilli() }
      val midnight = on.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
      // Each one until the next takes over.
      val rings = hours.mapIndexed { i, at -> AppTime(at, hours.getOrNull(i + 1) ?: midnight) }.filter { it.until > now }
      if (rings.isEmpty()) return@mapNotNull null
      AppReminder(
        id = with(e) { "${p.id}|$kind|$label|$calendar|$month-$day|$ahead" },
        title = listOfNotNull(if (e.kind == BIRTHDAY) p.name else "${p.name}: ${kindName(e)}", ageText(e)?.replace("Turns", "turns")).joinToString(" · "),
        text = listOfNotNull(
          if (ahead == 0) "Today" else "In ${plural(ahead, "day")}",
          dateText(e),
          p.presents.takeIf { it.isNotEmpty() && (e.kind == BIRTHDAY || e.kind == ANNIVERSARY) }?.let { (if (it.size == 1) "Planned present: " else "Planned presents: ") + it.joinToString(", ") },
        ).joinToString(" · "),
        color = "#2f5fb3",
        emoji = when (e.kind) {
          BIRTHDAY -> "🎂"
          ANNIVERSARY -> "❤️"
          DEATH -> "🌼"
          else -> "📅"
        },
        heading = "A day to remember",
        rule = AlarmRule(AlarmStyle.NOTIFICATION),
        times = rings,
      )
    }
  }
}

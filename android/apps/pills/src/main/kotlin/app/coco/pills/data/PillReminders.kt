package app.coco.pills.data

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppButton
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.ReminderSource
import app.coco.core.handover.Restart
import app.coco.pills.core.Ledger
import app.coco.pills.core.MISSED
import app.coco.pills.core.Pill
import app.coco.pills.core.SKIPPED
import app.coco.pills.core.Schedule
import app.coco.pills.core.State
import app.coco.pills.core.TAKEN
import app.coco.pills.core.Timetable
import app.coco.pills.core.amountText
import java.time.ZoneId

/**
 * What Coco Calendar rings for Pills (docs/pills/API.md "Reminders on the phone"): the doses of the next weeks, and the
 * low-stock notices. [onAnswered]: a dose was taken or skipped in Calendar (sync it).
 */
class PillReminders(repo: () -> PillsRepository, private val onAnswered: () -> Unit) : ReminderSource {
  private val repo by lazy(repo)
  private val zone get() = ZoneId.systemDefault()

  override suspend fun reminders(now: Long): List<AppReminder> {
    repo.reconcileMissed(zone, now)
    return repo.state.value.pills.filter { it.isActive }.mapNotNull { doses(it, now) } + lowStock(now)
  }

  private fun doses(p: Pill, now: Long): AppReminder? {
    val until = now + AHEAD
    // As if nobody answered any more: that way a schedule that counts from the last dose goes on after the one waiting now.
    val times = Timetable.occurrences(p, repo.state.value.records(p.id), zone, Long.MAX_VALUE, maxOf(p.startAt, now - 2 * DAY), until)
      // One missed a while ago can still be snoozed.
      .filter { it.state == State.MISSED && it.windowEnd > now - SNOOZED }
      .take(MOST).map { AppTime(it.dueAt, it.windowEnd) }
    if (times.isEmpty()) return null
    val schedule = p.schedule
    return AppReminder(
      id = p.id,
      title = if (p.strength.isBlank()) p.name else "${p.name} ${p.strength}",
      text = "Take ${amountText(p.doseAmount, p.doseUnit)}" + if (p.notes.isNotBlank()) " · ${p.notes}" else "",
      color = p.color,
      emoji = p.icon,
      heading = "Time for your pills",
      rule = p.alarmRule,
      nightAlarm = p.nightAlarm,
      buttons = listOf(AppButton(TAKE, "Taken"), AppButton(SKIP, "Skip")),
      times = times,
      restart = if (schedule is Schedule.Interval && schedule.from == "taken") Restart(TAKE, schedule.everyMinutes * 60_000L) else null,
    )
  }

  /** From the moment an ongoing pill reached its level, once a day until it is restocked. */
  private fun lowStock(now: Long): List<AppReminder> {
    val snap = repo.state.value
    return snap.pills.mapNotNull { p ->
      val stock = snap.stock(p.id)
      val since = repo.lowNoticeAt(p.id)
      if (!Ledger.isLow(p, stock)) {
        if (since != null) repo.setLowNoticeAt(p.id, null)
        return@mapNotNull null
      }
      val first = since ?: now.also { repo.setLowNoticeAt(p.id, it) }
      val today = first + (now - first) / DAY * DAY
      AppReminder(
        id = LOW + p.id,
        title = p.name,
        text = "Only ${amountText(Ledger.shown(stock), p.doseUnit)} left. Time to buy more.",
        color = p.color,
        emoji = p.icon,
        heading = "Time to buy more",
        rule = AlarmRule(AlarmStyle.NOTIFICATION),
        times = (0 until AHEAD / DAY).map { AppTime(today + it * DAY, today + (it + 1) * DAY) },
      )
    }
  }

  override suspend fun onAnswers(answers: List<AppAnswer>) {
    for (a in answers) {
      // One that came before, or that was answered here since, stays as it is.
      val known = repo.state.value.records(a.id)[a.dueAt]
      if (known != null && known.status != MISSED && known.at >= a.at) continue
      repo.answer(a.id, a.dueAt, if (a.button == TAKE) TAKEN else SKIPPED, zone, a.at)
    }
    onAnswered()
  }

  companion object {
    const val TAKE = "take"
    const val SKIP = "skip"
    private const val LOW = "low:"

    private const val DAY = 86_400_000L
    private const val AHEAD = 30 * DAY

    /** The longest a snooze can last (four hours, then half an hour to answer), a few times over. */
    private const val SNOOZED = DAY / 2

    /** Times of one pill: every few minutes for weeks is more than two apps can hand over. */
    private const val MOST = 500
  }
}

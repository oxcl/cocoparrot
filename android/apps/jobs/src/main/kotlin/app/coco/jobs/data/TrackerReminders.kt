package app.coco.jobs.data

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.ReminderSource
import app.coco.core.push.CocoPush
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What Coco Calendar on this phone rings for the jobs with days to come ([due]), wherever they are kept. */
class TrackerReminders(private val due: suspend () -> List<DueJob>) : ReminderSource {
  override suspend fun reminders(now: Long): List<AppReminder> = remindersFor(due(), now, ZoneId.systemDefault())

  /** The reminders have no buttons of ours. */
  override suspend fun onAnswers(answers: List<AppAnswer>) = Unit
}

/** Whether the server notifies this phone of a follow-up, so that Calendar need not ring for it too. */
fun followUpsArePushed(choice: String? = CocoPush.choice.value): Boolean = choice !in setOf(null, "none")

/** Further than this the list is made again long before. */
private const val AHEAD_DAYS = 60L

/** A deadline rings the day before and on the day, a follow-up on its day, in the morning. */
internal fun remindersFor(jobs: List<DueJob>, now: Long, zone: ZoneId): List<AppReminder> {
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

  /** From the morning of [day] until midnight; null when that is over or far off. */
  fun ring(id: String, job: DueJob, title: String, day: LocalDate): AppReminder? {
    val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    if (until <= now || day > today.plusDays(AHEAD_DAYS)) return null
    return AppReminder(
      id = "$id|${job.id}|$day",
      title = title,
      text = listOf(job.title, job.company).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { job.url ?: "A job you saved" },
      color = "#2f5fb3",
      emoji = "💼",
      heading = "Your job search",
      rule = AlarmRule(AlarmStyle.NOTIFICATION),
      times = listOf(AppTime(day.atTime(DUE_HOUR, 0).atZone(zone).toInstant().toEpochMilli(), until)),
    )
  }
  return jobs.flatMap { job ->
    val deadline = job.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val follow = job.followUpAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    listOfNotNull(
      deadline?.let { ring("tomorrow", job, "Apply by tomorrow", it.minusDays(1)) },
      deadline?.let { ring("today", job, "Last day to apply", it) },
      follow?.let { ring("followup", job, "Follow up on your application", it) },
    )
  }
}

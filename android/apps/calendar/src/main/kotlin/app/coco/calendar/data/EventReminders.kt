package app.coco.calendar.data

import android.content.Context
import android.text.format.DateFormat
import app.coco.calendar.CalendarLinks
import app.coco.calendar.core.Alert
import app.coco.calendar.core.EventText
import app.coco.calendar.core.MeetingLink
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.timeFor
import app.coco.core.calendar.Zones
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppButton
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.Begins
import app.coco.core.handover.ReminderSource

/**
 * What Coco Cloud on this phone rings for Calendar (docs/calendar/API.md "Which alerts an event has"): the alerts of the next weeks.
 * [onDone]: a reminder was done there (sync it).
 */
class EventReminders(private val context: Context, repo: () -> CalendarRepository, private val onDone: () -> Unit = {}) : ReminderSource {
  private val repo by lazy(repo)

  override suspend fun reminders(now: Long): List<AppReminder> {
    val agenda = repo.agenda()
    // By the hour, so that the agenda's answer is used again.
    val hour = Math.floorDiv(now, HOUR) * HOUR
    return agenda.ringingBetween(hour - SNOOZED + Alert.BEFORE.first * MINUTE - DAY, hour + HOUR + AHEAD + Alert.BEFORE.last * MINUTE).flatMap { o ->
      agenda.snapshot.ringing(o.event).mapNotNull { alert ->
        val at = alert.timeFor(o.allDay, o.startAt, agenda.zone)
        val until = until(o, at, agenda.zone)
        // One that had passed when the event, or this phone's copy of it, came to be stays silent.
        if (at < agenda.snapshot.silentBefore(o.event) || at > now + AHEAD || until <= now - SNOOZED) null else reminder(o, alert, AppTime(at, until), agenda.zone)
      }
    }.distinctBy { it.id }.sortedBy { it.times.single().dueAt }.take(MOST)
  }

  private fun reminder(o: Occurrence, alert: Alert, time: AppTime, zone: String) = AppReminder(
    id = "${prefix(o)}${alert.before}|${alert.style.wire}",
    title = o.title.ifBlank { "(No title)" },
    text = EventText.reminder(o, time.dueAt, zone, DateFormat.is24HourFormat(context)),
    color = o.color,
    heading = "Coming up",
    rule = alert.rule,
    buttons = listOfNotNull(AppButton(DONE, "Done").takeIf { o.event.isReminder }, MeetingLink.of(o.event)?.let { AppButton(JOIN, "Join", it) }),
    times = listOf(time),
    begins = Begins(o.startAt, o.allDay, waits = o.event.isReminder),
    link = CalendarLinks.event(o).toString(),
    thing = prefix(o),
    looksLike = if (o.event.person != null) BIRTHDAY_APP else null,
  )

  /** Done: on every phone, whatever other alerts it has. */
  override suspend fun onAnswers(answers: List<AppAnswer>) {
    for (a in answers.filter { it.button == DONE }) {
      val near = repo.agenda().ringingBetween(a.dueAt + Alert.BEFORE.first * MINUTE - HOUR, a.dueAt + Alert.BEFORE.last * MINUTE + HOUR)
      val o = near.firstOrNull { a.id.startsWith(prefix(it)) } ?: continue
      if (!o.event.isDone) repo.setDone(o.eventId, o.start, true)
    }
    onDone()
  }

  companion object {
    const val DONE = "done"
    const val JOIN = "join"

    /** Its dates come from the server, but ring as that app's when it is on this phone. */
    const val BIRTHDAY_APP = "com.cocoparrot.birthday"
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    /** Coco Cloud asks for a new list every day; this long it does without, should the phone not let this app start. */
    private const val AHEAD = 60 * DAY

    /** What is over can still be snoozed, so it stays on the list. */
    private const val SNOOZED = DAY

    /** More than this is more than two apps can hand over. */
    private const val MOST = 500

    /** Without a length, or with an alert set for after its end, an event can be reminded of this long. */
    private const val AT_LEAST = 30 * MINUTE

    /** A reminder waits a day for its Done. */
    private const val REMINDER = DAY

    /** The same event at the same time, whichever copy it comes from. */
    private fun prefix(o: Occurrence) = "${o.event.identity}|${if (o.allDay) Zones.isoDay(o.firstDay) else o.startAt}|"

    /** Until when an alert that went off [at] is worth ringing: the event's end, for an all-day one the end of its first day, for a reminder a day. */
    private fun until(o: Occurrence, at: Long, zone: String): Long {
      val end = when {
        o.allDay -> Zones.toEpoch(Zones.isoDay(o.firstDay + 1), zone)
        o.event.isReminder -> o.startAt + REMINDER
        o.endAt > o.startAt -> o.endAt
        else -> o.startAt + AT_LEAST
      }
      return if (at < end) end else at + AT_LEAST
    }
  }
}

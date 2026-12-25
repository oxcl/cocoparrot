package app.coco.calendar.alarm

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.coco.calendar.CalendarBrand
import app.coco.calendar.CalendarLinks
import app.coco.calendar.R
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.Alert
import app.coco.calendar.core.EventText
import app.coco.calendar.core.MeetingLink
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.timeFor
import app.coco.calendar.data.CalendarRepository
import app.coco.core.alarm.AlarmAction
import app.coco.core.alarm.AlarmApp
import app.coco.core.alarm.AlarmContent
import app.coco.core.alarm.AlarmFeed
import app.coco.core.alarm.AlarmSource
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.DueAlarm
import app.coco.core.alarm.RungFor
import app.coco.core.alarm.SqlAlarmStates
import app.coco.core.calendar.Zones
import app.coco.core.push.CocoNotifier
import app.coco.core.store.SqlDb
import kotlinx.coroutines.CoroutineScope

/**
 * Calendar's part of the shared alarms, for `CocoAlarms.install`: its events and what other apps want rung. [onDone]: a reminder was done (sync it); [onNext]: when
 * the phone looks at its alarms next (tell the server).
 */
fun calendarAlarms(
  context: Context,
  repo: () -> CalendarRepository,
  db: () -> SqlDb,
  reminders: AppReminders,
  scope: CoroutineScope,
  onDone: () -> Unit = {},
  onNext: (Long?) -> Unit = {},
  clock: () -> Long = System::currentTimeMillis,
) = AlarmApp(
  source = AllAlarms(context, EventAlarms(context, repo, onDone, clock), reminders, scope),
  states = { SqlAlarmStates(db()) },
  brand = CalendarBrand,
  smallIcon = R.drawable.ic_stat_calendar,
  heading = "Coming up",
  alarmChannelName = "Event alarms",
  reminderChannelName = "Event reminders",
  onNext = onNext,
  clock = clock,
)

/** What the alarm engine asks about events (docs/calendar/API.md "Which alerts an event has"): the alerts due, and when the next one is. */
class EventAlarms(private val context: Context, repo: () -> CalendarRepository, private val onDone: () -> Unit, private val clock: () -> Long) : AlarmSource {
  private val repo by lazy(repo)

  override suspend fun feed(now: Long): AlarmFeed {
    val agenda = repo.agenda()
    val due = nearby(agenda, now).flatMap { o ->
      agenda.snapshot.ringing(o.event).mapNotNull { alert ->
        // One that had passed when the event, or this phone's copy of it, came to be stays silent.
        due(o, alert, agenda.zone).takeIf { it.dueAt <= now && now < it.until && it.dueAt >= agenda.snapshot.silentBefore(o.event) }
      }
    }
    return AlarmFeed(due, agenda.nextAlertAt(now))
  }

  private fun due(o: Occurrence, alert: Alert, zone: String): DueAlarm {
    val at = alert.timeFor(o.allDay, o.startAt, zone)
    return DueAlarm(key(o, alert), at, until(o, at, zone), alert.rule)
  }

  override suspend fun find(key: String, now: Long): DueAlarm? {
    val o = occurrence(key) ?: return null
    val agenda = repo.agenda()
    // The key names the time and the alert: one that was moved or taken off is not found.
    return agenda.snapshot.ringing(o.event).firstOrNull { key(o, it) == key }?.let { due(o, it, agenda.zone) }
  }

  /** Every occurrence that can have an alert due now. Asked by the hour, so the agenda's answer is used again. */
  private fun nearby(agenda: Agenda, now: Long): List<Occurrence> {
    val hour = Math.floorDiv(now, HOUR) * HOUR
    return agenda.ringingBetween(hour + Alert.BEFORE.first * MINUTE - 2 * HOUR, hour + Alert.BEFORE.last * MINUTE + 3 * HOUR)
  }

  override suspend fun content(key: String): AlarmContent? {
    val o = occurrence(key) ?: return null
    val zone = repo.agenda().zone
    return AlarmContent(
      title = o.title.ifBlank { "(No title)" },
      text = EventText.reminder(o, clock(), zone, DateFormat.is24HourFormat(context)),
      color = runCatching { android.graphics.Color.parseColor(o.color) }.getOrDefault(CalendarBrand.notificationColor),
      open = CalendarLinks.openEvent(context, o),
      actions = listOfNotNull(if (o.event.isReminder) AlarmAction(DONE, "Done") else AlarmAction.Dismiss, MeetingLink.of(o.event)?.let { AlarmAction(JOIN, "Join") }),
      at = if (o.allDay) null else o.startAt,
      rungFor = if (o.event.person != null) RungFor.of(context, BIRTHDAY_APP) else null,
    )
  }

  private suspend fun occurrence(key: String): Occurrence? = nearby(repo.agenda(), clock()).firstOrNull { key.startsWith(prefix(it)) }

  /** Done: on every phone, whatever other alerts it has. Join: opens the meeting, and this alert is over. */
  override suspend fun onAction(key: String, actionId: String) {
    val o = occurrence(key)
    if (actionId == DONE) {
      if (o != null) repo.setDone(o.eventId, o.start, true)
      return onDone()
    }
    val link = o?.let { MeetingLink.of(it.event) }
    CocoAlarms.dismiss(key)
    if (link == null) return
    val open = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // From the full-screen alarm this opens it. From a notification's button Android (12 and later) lets no app open
    // anything, and says nothing about it: the link is then one more tap away.
    runCatching { context.startActivity(open) }
    joinNotice(o.title, open)
  }

  @SuppressLint("MissingPermission") // checked by canPost
  private fun joinNotice(title: String, open: Intent) {
    if (!CocoNotifier.canPost(context)) return
    val n = NotificationCompat.Builder(context, CocoAlarms.CHANNEL_REMINDER)
      .setSmallIcon(R.drawable.ic_stat_calendar)
      .setColor(CalendarBrand.notificationColor)
      .setContentTitle("Tap to join")
      .setContentText(title)
      .setContentIntent(PendingIntent.getActivity(context, JOIN_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
      .setSilent(true)
      .setAutoCancel(true)
      .setTimeoutAfter(5 * MINUTE)
      .build()
    NotificationManagerCompat.from(context).notify(JOIN, JOIN_ID, n)
  }

  companion object {
    const val JOIN = "join"
    const val DONE = "done"

    /** Its dates come from the server, but ring as that app's when it is on this phone. */
    const val BIRTHDAY_APP = "com.cocoparrot.birthday"
    private const val JOIN_ID = 2
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE

    /** Without a length, or with an alert set for after its end, an event can be reminded of this long. */
    private const val AT_LEAST = 30 * MINUTE

    /** A reminder waits a day for its Done. */
    private const val REMINDER = 24 * HOUR

    /** The alarm engine's key: the same alert of the same event at the same time, whichever copy it comes from. */
    fun key(o: Occurrence, alert: Alert) = "${prefix(o)}${alert.before}|${alert.style.wire}"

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

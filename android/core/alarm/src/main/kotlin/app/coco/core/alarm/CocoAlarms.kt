package app.coco.core.alarm

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.coco.core.common.CrashReporter
import app.coco.core.push.CocoNotifier
import app.coco.core.ui.CocoBrand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One app's part of the alarms. Installed once in `Application.onCreate` with [CocoAlarms.install]. */
class AlarmApp(
  val source: AlarmSource,
  /** Opened at the first refresh, on a worker thread. */
  states: () -> AlarmStates,
  val brand: CocoBrand,
  /** The notification icon. */
  val smallIcon: Int,
  /** Over what rings on the full-screen alarm: "Time for your pills". */
  val heading: String,
  /** The two channels' names in the phone's settings: "Pill alarms", "Pill reminders". */
  val alarmChannelName: String,
  val reminderChannelName: String,
  /**
   * When the phone has to look at its alarms next (null: nothing is coming), after every look. An app with a server tells
   * it, so that a push wakes the phone then: some phones drop the alarms of an app they put to sleep.
   */
  val onNext: (Long?) -> Unit = {},
  val clock: () -> Long = System::currentTimeMillis,
) {
  val states: AlarmStates by lazy(states)
}

/** A loud alarm that is ringing now, as the full-screen alarm shows it. */
data class RingingAlarm(val due: DueAlarm, val content: AlarmContent)

/**
 * What the phone does for reminders: [refresh] works out ([AlarmPlanner]) what has to ring or go away, does it, and sets
 * the one exact alarm for the next thing that has to happen. Call it whenever something may have changed: at start, after
 * any change to the data or a sync. The engine calls it itself when the alarm goes off, after a button, a restart, an
 * update and a change of the clock or time zone.
 */
@SuppressLint("StaticFieldLeak") // the application's context
object CocoAlarms {
  const val CHANNEL_ALARM = "loud"
  const val CHANNEL_REMINDER = "reminder"

  /** The notification of [AlarmRingService]. */
  internal const val CHANNEL_RINGING = "ringing"

  private const val NOTIFICATION_ID = 1

  /** How long a loud alarm sounds each time it rings. */
  private const val SOUND_MS = 10 * 60_000L

  /** The alarm of [tryOut]. */
  internal const val TEST_KEY = "coco-test"
  private const val TEST_MS = 60_000L

  /** When the app could not say what is due, it is asked again after this. */
  private const val RETRY_MS = 5 * 60_000L

  private class Installed(val context: Context, val app: AlarmApp)

  @Volatile private var installed: Installed? = null
  private val mutex = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> installed?.let { CrashReporter.record(it.context, e) } })

  private val _ringing = MutableStateFlow<List<RingingAlarm>>(emptyList())

  /** The loud alarms ringing now (not snoozed, not dismissed), oldest first; as of the last refresh. */
  val ringing: StateFlow<List<RingingAlarm>> = _ringing.asStateFlow()

  private fun installed() = installed ?: error("Call CocoAlarms.install in Application.onCreate")

  internal val app: AlarmApp get() = installed().app

  fun install(context: Context, app: AlarmApp) {
    val i = Installed(context.applicationContext, app)
    installed = i
    AlarmSound.set(i.context, null)
    _ringing.value = emptyList()
    createChannels(i)
  }

  private fun createChannels(i: Installed) {
    val nm = i.context.getSystemService(NotificationManager::class.java)
    // The one that made the noise itself, before AlarmSound: a channel's sound can't be changed.
    nm.deleteNotificationChannel("alarm")
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_ALARM, i.app.alarmChannelName, NotificationManager.IMPORTANCE_HIGH).apply {
        description = "Rings like a clock alarm until you answer"
        setSound(null, null) // AlarmSound
        enableVibration(false)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      },
    )
    nm.createNotificationChannel(NotificationChannel(CHANNEL_RINGING, "Alarm is ringing", NotificationManager.IMPORTANCE_LOW))
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_REMINDER, i.app.reminderChannelName, NotificationManager.IMPORTANCE_HIGH).apply {
        description = "A notification when something is due"
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      },
    )
  }

  /** Does what the plan says and sets the next alarm. Safe to call at any time and from any thread. */
  suspend fun refresh() = pass()

  /** [refresh] in the background, not tied to the caller's life. */
  fun requestRefresh(): Job = scope.launch { refresh() }

  /** A loud alarm in [inMs], by the same way as a real one: the exact alarm, the sound, the screen. */
  suspend fun tryOut(inMs: Long = 10_000) {
    val i = installed()
    tests(i).edit().putLong(TEST_KEY, i.app.clock() + inMs).commit()
    withContext(Dispatchers.IO) { i.app.states.remove(TEST_KEY) }
    refresh()
  }

  /** Kept on the phone, so it also rings when the process is gone by then. */
  private fun tests(i: Installed) = i.context.getSharedPreferences("test-alarm", Context.MODE_PRIVATE)

  private fun test(i: Installed, now: Long): DueAlarm? =
    tests(i).getLong(TEST_KEY, 0).takeIf { now < it + TEST_MS }?.let { DueAlarm(TEST_KEY, it, it + TEST_MS, AlarmRule(AlarmStyle.ALARM, nagMax = 0)) }

  private val testContent get() = AlarmContent(
    title = "Test alarm", text = "This is how a loud alarm rings.", color = 0xFF6B8E23.toInt(), emoji = "⏰",
    open = screen(installed().context), actions = listOf(AlarmAction("stop", "Stop")),
  )

  internal fun screen(context: Context) = Intent(context, CocoAlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  private suspend fun content(i: Installed, key: String) = if (key == TEST_KEY) testContent else i.app.source.content(key)

  /**
   * What a button does, wherever it is (the notification, the full-screen alarm, the app's own screens): silences the
   * thing, then snoozes, dismisses or hands [actionId] to the app, and looks at everything again.
   */
  suspend fun answer(key: String, actionId: String) = withContext(Dispatchers.IO) {
    if (key == TEST_KEY) {
      tests(installed()).edit().clear().commit()
      refresh()
    } else when (actionId) {
      AlarmAction.SNOOZE -> snooze(key)
      AlarmAction.DISMISS -> dismiss(key)
      else -> {
        val i = installed()
        guarded(i) { cancel(i, key) }
        guarded(i) { i.app.source.onAction(key, actionId) }
        refresh()
      }
    }
  }

  /** [answer] in the background, not tied to the caller's life: a screen may close while it runs. */
  fun requestAnswer(key: String, actionId: String): Job = scope.launch { answer(key, actionId) }

  /** Silent for [minutes] (the rule's snooze time when null), then it rings again. Nothing when it isn't due. */
  suspend fun snooze(key: String, minutes: Int? = null) = change(key) { due, state, now ->
    (state ?: AlarmState(key, 1, now)).copy(snoozedUntil = now + (minutes ?: due.rule.snoozeMin) * 60_000L, dismissed = false)
  }

  /** It never rings again while it is due. Nothing when it isn't due. */
  suspend fun dismiss(key: String) = change(key) { _, state, now ->
    (state ?: AlarmState(key, 1, now)).copy(snoozedUntil = null, dismissed = true)
  }

  private suspend fun change(key: String, new: (DueAlarm, AlarmState?, Long) -> AlarmState) {
    val i = installed()
    // Silent at once, and again below: a refresh under way may be posting it right now.
    withContext(Dispatchers.IO) { guarded(i) { cancel(i, key) } }
    pass { due, now ->
      cancel(i, key)
      due.firstOrNull { it.key == key }?.let { d -> i.app.states.put(new(d, i.app.states.all().firstOrNull { it.key == key }, now)) }
    }
  }

  /**
   * One look at everything. [change] is applied to the states first. Not cancelled half-way (by a screen that closes): a
   * ring would then be remembered without having been heard.
   */
  private suspend fun pass(change: ((List<DueAlarm>, Long) -> Unit)? = null) = withContext(Dispatchers.IO + NonCancellable) {
    mutex.withLock {
      val i = installed()
      val source = i.app.source
      val states = i.app.states
      val now = i.app.clock()
      guarded(i) { WakeLog.woke(i.context, now) }
      // Whatever fails (one reminder that cannot be shown, say) must not stop the rest or the next alarm.
      guarded(i) { source.prepare(now) }
      val plan = guarded(i) {
        val feed = source.feed(now).let { it.copy(due = it.due + listOfNotNull(test(i, now))) }
        // What was snoozed past its end is still there to ring.
        val listed = feed.due.mapTo(HashSet()) { it.key }
        val held = states.all().filter { it.key !in listed && it.holdUntil > now }.mapNotNull { s -> guarded(i) { source.find(s.key, now) } }
        val due = feed.due + held
        if (change != null) guarded(i) { change(due, now) }
        due to AlarmPlanner.plan(due, feed.nextDueAt, states.all(), now)
      }
      if (plan != null) {
        for (step in plan.second.steps) guarded(i) {
          when (step) {
            is AlarmStep.Ring -> {
              // Remembered first, so a reminder that fails does not fail again and again.
              val snoozed = states.all().firstOrNull { it.key == step.due.key }?.snoozedUntil
              states.put(AlarmState(step.due.key, step.rings, now, snoozed))
              content(i, step.due.key)?.let { ring(i, step.due, it, now) }
            }
            is AlarmStep.Clear -> {
              cancel(i, step.key)
              states.remove(step.key)
            }
          }
        }
        guarded(i) {
          val heard = ringing(i, plan.first, now)
          _ringing.value = heard
          val last = states.all().filter { s -> heard.any { it.due.key == s.key } }.maxOfOrNull { it.lastRingAt }
          AlarmSound.set(i.context, last?.let { it + SOUND_MS - now })
        }
        // Over whatever is on the screen, like a clock alarm; the full-screen notification alone does that only on a
        // locked phone. Android ignores it where "Display over other apps" is off.
        if (plan.second.steps.any { it is AlarmStep.Ring && it.due.rule.style == AlarmStyle.ALARM }) guarded(i) { i.context.startActivity(screen(i.context)) }
      }
      val extra = guarded(i) { source.extras(now) }
      val wakeAt = listOfNotNull(if (plan != null) plan.second.wakeAt else now + RETRY_MS, extra).minOrNull()
        ?.coerceAtLeast(now + 1000)
      guarded(i) { schedule(i, wakeAt) }
      guarded(i) { WakeLog.expect(i.context, wakeAt) }
      guarded(i) { i.app.onNext(wakeAt) }
      Unit
    }
  }

  private suspend fun ringing(i: Installed, due: List<DueAlarm>, now: Long): List<RingingAlarm> {
    val heard = i.app.states.all().filter { !it.dismissed && !it.snoozing }.associateBy { it.key }
    return due.filter { d -> d.rule.style == AlarmStyle.ALARM && heard[d.key]?.let { now < maxOf(d.until, it.holdUntil) } == true }.distinctBy { it.key }.sortedBy { it.dueAt }
      .mapNotNull { d -> guarded(i) { content(i, d.key) }?.let { RingingAlarm(d, it) } }
  }

  /** Runs [block]; a failure is recorded (the next launch shows it), gives null, and the rest carries on. */
  private inline fun <T> guarded(i: Installed, block: () -> T): T? =
    try {
      block()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      CrashReporter.record(i.context, e)
      null
    }

  private fun tag(key: String) = "alarm:$key"

  private fun cancel(i: Installed, key: String) = NotificationManagerCompat.from(i.context).cancel(tag(key), NOTIFICATION_ID)

  /** The data makes each button of each thing its own PendingIntent; the receiver reads it back. */
  private fun button(i: Installed, key: String, actionId: String): PendingIntent =
    PendingIntent.getBroadcast(
      i.context, 0, Intent(i.context, AlarmActionReceiver::class.java).setData(Uri.fromParts("coco-alarm", key, actionId)),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  @SuppressLint("MissingPermission") // checked by canPost
  private fun ring(i: Installed, due: DueAlarm, c: AlarmContent, now: Long) {
    val context = i.context
    if (!CocoNotifier.canPost(context)) return
    val loud = due.rule.style == AlarmStyle.ALARM
    val builder = NotificationCompat.Builder(context, if (loud) CHANNEL_ALARM else CHANNEL_REMINDER)
      .setSmallIcon(smallIcon(context, c.rungFor))
      .setLargeIcon(c.rungFor?.icon)
      .setSubText(c.rungFor?.name)
      .setColor(c.color)
      .setContentTitle(listOfNotNull(c.emoji, c.title).joinToString(" "))
      .setContentText(c.text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(c.text))
      .setShowWhen(c.at != null)
      .setWhen(c.at ?: due.dueAt)
      .setCategory(if (loud) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
      .setPriority(NotificationCompat.PRIORITY_MAX)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setContentIntent(
        PendingIntent.getActivity(
          context, due.key.hashCode(), Intent(c.open).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
      )
      .setTimeoutAfter(maxOf(60_000L, due.until - now))
    for (a in buttons(c.actions, due)) builder.addAction(0, a.label, button(i, due.key, a.id))
    if (loud) {
      builder.setOngoing(true)
      builder.setFullScreenIntent(
        PendingIntent.getActivity(
          context, 0, screen(context),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
        true,
      )
    }
    NotificationManagerCompat.from(context).notify(tag(due.key), NOTIFICATION_ID, builder.build())
  }

  /** The icon in the status bar: that of the app it is rung for, else the ringing app's. */
  internal fun smallIcon(context: Context, rungFor: RungFor?): IconCompat =
    rungFor?.smallIcon?.let { IconCompat.createWithBitmap(it) } ?: IconCompat.createWithResource(context, app.smallIcon)

  /** The app's main button, Snooze, then the others. */
  internal fun buttons(actions: List<AlarmAction>, due: DueAlarm): List<AlarmAction> =
    if (due.key == TEST_KEY) actions else actions.take(1) + AlarmAction(AlarmAction.SNOOZE, "Snooze ${due.rule.snoozeMin} min") + actions.drop(1)

  /** The one exact alarm (a clock alarm: it works in Doze) for the next thing to happen; none when nothing is going to. */
  private fun schedule(i: Installed, wakeAt: Long?) {
    val context = i.context
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val am = context.getSystemService(AlarmManager::class.java)
    val wake = PendingIntent.getBroadcast(context, 0, Intent(context, AlarmWakeReceiver::class.java), flags)
    when {
      wakeAt == null -> am.cancel(wake)
      AlarmPermissions.canSetExact(context) -> {
        // What the phone opens when its "next alarm" is tapped.
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { PendingIntent.getActivity(context, 0, it, flags) }
        am.setAlarmClock(AlarmManager.AlarmClockInfo(wakeAt, open), wake)
      }
      // Without the permission the phone may delay it by minutes; the screens ask for the permission.
      else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wakeAt, wake)
    }
  }
}

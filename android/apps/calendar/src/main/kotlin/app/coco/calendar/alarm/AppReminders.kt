package app.coco.calendar.alarm

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import androidx.core.content.edit
import app.coco.calendar.CalendarApp
import app.coco.calendar.CalendarBrand
import app.coco.core.alarm.AlarmAction
import app.coco.core.alarm.AlarmContent
import app.coco.core.alarm.AlarmFeed
import app.coco.core.alarm.AlarmPermissions
import app.coco.core.alarm.AlarmSource
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.DueAlarm
import app.coco.core.alarm.RungFor
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppLink
import app.coco.core.handover.AppLinkProvider
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.Exchange
import app.coco.core.handover.Exchanged
import app.coco.core.handover.LinkJson
import app.coco.core.handover.Snooze
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException
import java.time.ZoneId

/**
 * What the other Coco apps on this phone want rung (docs/SHARED.md §12), kept here so that it rings whether or not they
 * run. They own it: a tapped button is told to them, and waits here until they have written it down.
 */
class AppReminders(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {
  @Serializable
  private data class Kept(val at: Long, val zone: String, val reminders: List<AppReminder>, val answers: List<AppAnswer> = emptyList())

  data class Found(val packageName: String, val reminder: AppReminder, val time: AppTime) {
    val key get() = "$PREFIX$packageName|${reminder.id}|${time.dueAt}"
  }

  private val prefs by lazy { context.getSharedPreferences("app-reminders", Context.MODE_PRIVATE) }
  private val lock = Any()
  private var read: Map<String, Kept>? = null

  /** When each app was last asked for news. */
  private val asked = HashMap<String, Long>()

  private fun kept(): Map<String, Kept> = read ?: prefs.all.mapNotNull { (app, json) ->
    // Written by an older version of this app: the owner of the reminders sends them again.
    runCatching { app to LinkJson.decodeFromString(Kept.serializer(), json as String) }.getOrNull()
  }.toMap().also { read = it }

  private fun keep(app: String, kept: Kept?) {
    read = if (kept == null) kept() - app else kept() + (app to kept)
    prefs.edit(commit = true) { if (kept == null) remove(app) else putString(app, LinkJson.encodeToString(Kept.serializer(), kept)) }
  }

  /** Takes an app's whole list. The answers it hasn't confirmed still count: it may have made the list before it knew. */
  fun exchange(app: String, e: Exchange): Exchanged = synchronized(lock) {
    val waiting = kept()[app]?.answers.orEmpty() - e.received.toSet()
    val reminders = e.reminders.map { r -> waiting.filter { it.id == r.id }.fold(r, AppReminder::after) }
    keep(app, Kept(clock(), e.zone, reminders, waiting))
    Exchanged(waiting, AlarmPermissions.ready(context, loud = reminders.any { it.canBeLoud }))
  }

  /** Whether any of them can ring as a loud alarm. */
  fun anyLoud(): Boolean = synchronized(lock) { kept().values.any { k -> k.reminders.any { it.canBeLoud } } }

  fun all(): List<Found> = synchronized(lock) { kept().flatMap { (app, k) -> k.reminders.flatMap { r -> r.times.map { Found(app, r, it) } } } }

  fun find(key: String): Found? {
    val (app, rest) = key.removePrefix(PREFIX).let { it.substringBefore('|') to it.substringAfter('|') }
    val dueAt = rest.substringAfterLast('|').toLongOrNull()
    val reminder = synchronized(lock) { kept()[app]?.reminders?.firstOrNull { it.id == rest.substringBeforeLast('|') } } ?: return null
    return reminder.times.firstOrNull { it.dueAt == dueAt }?.let { Found(app, reminder, it) }
  }

  /** [button] was tapped. Nothing when it was answered already. */
  fun answer(key: String, button: String) = synchronized(lock) {
    val f = find(key) ?: return@synchronized
    val k = kept().getValue(f.packageName)
    val a = AppAnswer(f.reminder.id, f.time.dueAt, button, clock())
    keep(f.packageName, k.copy(reminders = k.reminders.map { if (it.id == a.id) it.after(a) else it }, answers = k.answers + a))
  }

  /** Forgets the apps that are gone from the phone. */
  fun tidy() = synchronized(lock) {
    for (app in kept().keys.toList()) if (!installed(app)) keep(app, null)
  }

  private fun installed(app: String) = try {
    context.packageManager.getPackageInfo(app, 0)
    true
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  /** The apps to ask for news now: those without a list, with an answer waiting, or whose list is old or for another time zone. */
  private fun toAsk(): List<AppLink.Peer> {
    val now = clock()
    val zone = ZoneId.systemDefault().id
    val apps = AppLink.find(context, AppLink.APP)
    return synchronized(lock) {
      apps.filter { app ->
        val k = kept()[app.packageName]
        val last = asked[app.packageName] ?: 0
        val due = when {
          k == null || k.answers.isNotEmpty() || k.zone != zone -> now >= last + SOON
          now - k.at > DAY -> now >= last + LATER
          else -> false
        }
        due.also { if (it) asked[app.packageName] = now }
      }
    }
  }

  /** Calls the apps that should send their list or take an answer, or just [app]. Blocking; one that doesn't answer is asked again later. */
  fun askForNews(app: String? = null) {
    for (peer in if (app == null) toAsk() else AppLink.find(context, AppLink.APP).filter { it.packageName == app }) {
      try {
        AppLink.call(context, peer, AppLink.NEWS)
      } catch (_: IOException) {
        // The phone doesn't let it start now. What it wants rung is here; its answers wait.
      }
    }
  }

  companion object {
    const val PREFIX = "app|"
    private const val SOON = 10 * 60_000L
    private const val LATER = 6 * 3_600_000L
    private const val DAY = 86_400_000L
  }
}

/** The events' alarms and the other apps' [reminders], as one source for the engine. */
class AllAlarms(private val context: Context, private val events: AlarmSource, private val reminders: AppReminders, private val scope: CoroutineScope) : AlarmSource {
  private fun ofApp(key: String) = key.startsWith(AppReminders.PREFIX)

  override suspend fun prepare(now: Long) {
    events.prepare(now)
    reminders.tidy()
    // Not here: the other app calls back with its list, which leads to another look.
    scope.launch { reminders.askForNews() }
  }

  override suspend fun feed(now: Long): AlarmFeed {
    val e = events.feed(now)
    val all = reminders.all()
    val due = all.filter { it.time.dueAt <= now && now < it.time.until }.map { due(it, now) }
    return AlarmFeed(e.due + due, listOfNotNull(e.nextDueAt, all.map { it.time.dueAt }.filter { it > now }.minOrNull()).minOrNull())
  }

  private fun due(f: AppReminders.Found, now: Long) = DueAlarm(f.key, f.time.dueAt, f.time.until, f.reminder.ruleAt(now, ZoneId.systemDefault()))

  override suspend fun find(key: String, now: Long): DueAlarm? = if (ofApp(key)) reminders.find(key)?.let { due(it, now) } else events.find(key, now)

  override suspend fun content(key: String): AlarmContent? {
    if (!ofApp(key)) return events.content(key)
    val f = reminders.find(key) ?: return null
    val r = f.reminder
    return AlarmContent(
      title = r.title,
      text = r.text,
      color = runCatching { Color.parseColor(r.color) }.getOrDefault(CalendarBrand.notificationColor),
      open = context.packageManager.getLaunchIntentForPackage(f.packageName) ?: return null,
      actions = r.buttons.map { AlarmAction(it.id, it.label) }.ifEmpty { listOf(AlarmAction.Dismiss) },
      at = f.time.dueAt,
      emoji = r.emoji,
      heading = r.heading,
      rungFor = RungFor.of(context, f.packageName),
    )
  }

  override suspend fun onAction(key: String, actionId: String) {
    if (!ofApp(key)) return events.onAction(key, actionId)
    val app = reminders.find(key)?.packageName ?: return
    reminders.answer(key, actionId)
    scope.launch { reminders.askForNews(app) }
  }

  override suspend fun extras(now: Long): Long? = events.extras(now)
}

/** Where the other Coco apps leave their reminders. */
class AppRemindersProvider : AppLinkProvider() {
  override suspend fun answer(context: Context, caller: String, method: String, body: String): String? = when (method) {
    AppLink.EXCHANGE -> {
      val answer = (context.applicationContext as CalendarApp).appReminders.exchange(caller, LinkJson.decodeFromString(Exchange.serializer(), body))
      CocoAlarms.requestRefresh()
      LinkJson.encodeToString(Exchanged.serializer(), answer)
    }
    AppLink.SNOOZE -> {
      val s = LinkJson.decodeFromString(Snooze.serializer(), body)
      CocoAlarms.snooze("${AppReminders.PREFIX}$caller|${s.id}|${s.dueAt}")
      ""
    }
    else -> null
  }
}

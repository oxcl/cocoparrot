package app.coco.coco.alarm

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import app.coco.coco.HubApp
import app.coco.coco.HubBrand
import app.coco.coco.R
import app.coco.core.alarm.AlarmAction
import app.coco.core.alarm.AlarmApp
import app.coco.core.alarm.AlarmContent
import app.coco.core.alarm.AlarmFeed
import app.coco.core.alarm.AlarmPermissions
import app.coco.core.alarm.AlarmSource
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.DueAlarm
import app.coco.core.alarm.RungFor
import app.coco.core.alarm.SqlAlarmStates
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppLink
import app.coco.core.handover.AppLinkProvider
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.Exchange
import app.coco.core.handover.Exchanged
import app.coco.core.handover.LinkJson
import app.coco.core.handover.Snooze
import app.coco.core.handover.after
import app.coco.core.push.CocoNotifier
import app.coco.core.store.AndroidSqlDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val key get() = key(packageName, reminder.id, time.dueAt)
  }

  private val prefs by lazy { context.getSharedPreferences("app-reminders", Context.MODE_PRIVATE) }
  private val lock = Any()
  private var read: Map<String, Kept>? = null

  private val _apps = MutableStateFlow(emptySet<String>())

  /** The apps with something to ring; known after the first look. */
  val apps: StateFlow<Set<String>> = _apps.asStateFlow()

  /** When each app was last asked for news. */
  private val asked = HashMap<String, Long>()

  private fun kept(): Map<String, Kept> = read ?: prefs.all.mapNotNull { (app, json) ->
    // Written by an older version of this app: the owner of the reminders sends them again.
    runCatching { app to LinkJson.decodeFromString(Kept.serializer(), json as String) }.getOrNull()
  }.toMap().also(::hold)

  private fun hold(all: Map<String, Kept>) {
    read = all
    _apps.value = all.filterValues { it.reminders.isNotEmpty() }.keys
  }

  private fun keep(app: String, kept: Kept?) {
    hold(if (kept == null) kept() - app else kept() + (app to kept))
    prefs.edit(commit = true) { if (kept == null) remove(app) else putString(app, LinkJson.encodeToString(Kept.serializer(), kept)) }
  }

  /** Takes an app's whole list. The answers it hasn't confirmed still count: it may have made the list before it knew. */
  fun exchange(app: String, e: Exchange): Exchanged = synchronized(lock) {
    val waiting = kept()[app]?.answers.orEmpty() - e.received.toSet()
    val reminders = waiting.fold(e.reminders) { left, a -> left.after(a) }
    keep(app, Kept(clock(), e.zone, reminders, waiting))
    Exchanged(waiting, AlarmPermissions.ready(context, loud = reminders.any { it.canBeLoud }))
  }

  fun all(): List<Found> = synchronized(lock) { kept().flatMap { (app, k) -> k.reminders.flatMap { r -> r.times.map { Found(app, r, it) } } } }

  fun find(key: String): Found? {
    val (app, rest) = key.let { it.substringBefore('|') to it.substringAfter('|') }
    val dueAt = rest.substringAfterLast('|').toLongOrNull()
    val reminder = synchronized(lock) { kept()[app]?.reminders?.firstOrNull { it.id == rest.substringBeforeLast('|') } } ?: return null
    return reminder.times.firstOrNull { it.dueAt == dueAt }?.let { Found(app, reminder, it) }
  }

  /** [button] was tapped. Nothing when it was answered already. */
  fun answer(key: String, button: String) = synchronized(lock) {
    val f = find(key) ?: return@synchronized
    val k = kept().getValue(f.packageName)
    val a = AppAnswer(f.reminder.id, f.time.dueAt, button, clock())
    keep(f.packageName, k.copy(reminders = k.reminders.after(a), answers = k.answers + a))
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
    fun key(app: String, id: String, dueAt: Long) = "$app|$id|$dueAt"

    private const val SOON = 10 * 60_000L
    private const val LATER = 6 * 3_600_000L
    private const val DAY = 86_400_000L
  }
}

/** What the phone rings, for the alarm engine. */
fun hubAlarms(context: Context, reminders: AppReminders, scope: CoroutineScope, onNext: (Long?) -> Unit = {}, clock: () -> Long = System::currentTimeMillis) = AlarmApp(
  source = RemindersSource(context, reminders, scope, clock),
  states = { SqlAlarmStates(AndroidSqlDb(context, "alarms.db", 1, listOf(SqlAlarmStates.TABLE))) },
  brand = HubBrand,
  smallIcon = R.drawable.ic_stat_push,
  heading = "Reminders",
  alarmChannelName = "Alarms",
  reminderChannelName = "Reminders",
  onNext = onNext,
  clock = clock,
)

/** The apps' [reminders] as the engine asks for them. */
class RemindersSource(private val context: Context, private val reminders: AppReminders, private val scope: CoroutineScope, private val clock: () -> Long) : AlarmSource {
  override suspend fun prepare(now: Long) {
    reminders.tidy()
    // Not here: the other app calls back with its list, which leads to another look.
    scope.launch { reminders.askForNews() }
  }

  override suspend fun feed(now: Long): AlarmFeed {
    val all = reminders.all()
    return AlarmFeed(all.filter { it.time.dueAt <= now && now < it.time.until }.map { due(it, now) }, all.map { it.time.dueAt }.filter { it > now }.minOrNull())
  }

  private fun due(f: AppReminders.Found, now: Long) = DueAlarm(f.key, f.time.dueAt, f.time.until, f.reminder.ruleAt(now, ZoneId.systemDefault()))

  override suspend fun find(key: String, now: Long): DueAlarm? = reminders.find(key)?.let { due(it, now) }

  override suspend fun content(key: String): AlarmContent? {
    val f = reminders.find(key) ?: return null
    val r = f.reminder
    val begins = r.begins
    return AlarmContent(
      title = r.title,
      text = listOfNotNull(begins?.away(clock(), ZoneId.systemDefault()), r.text.ifEmpty { null }).joinToString(" · "),
      color = runCatching { Color.parseColor(r.color) }.getOrDefault(HubBrand.notificationColor),
      open = r.link?.let { Intent(Intent.ACTION_VIEW, it.toUri()).setPackage(f.packageName) } ?: context.packageManager.getLaunchIntentForPackage(f.packageName) ?: return null,
      actions = r.buttons.partition { it.link == null }.let { (own, links) -> own.map { AlarmAction(it.id, it.label) }.ifEmpty { listOf(AlarmAction.Dismiss) } + links.map { AlarmAction(it.id, it.label) } },
      at = if (begins == null) f.time.dueAt else begins.at.takeUnless { begins.allDay },
      emoji = r.emoji,
      heading = r.heading,
      rungFor = r.looksLike?.let { RungFor.of(context, it) } ?: RungFor.of(context, f.packageName),
    )
  }

  override suspend fun onAction(key: String, actionId: String) {
    val f = reminders.find(key) ?: return
    val button = f.reminder.buttons.firstOrNull { it.id == actionId }
    if (button?.link != null) return open(key, f.reminder.title, button.label, button.link!!)
    reminders.answer(key, actionId)
    scope.launch { reminders.askForNews(f.packageName) }
  }

  /** The button's link opens, and this reminder is over. */
  private suspend fun open(key: String, title: String, label: String, link: String) {
    CocoAlarms.dismiss(key)
    val open = Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // From the full-screen alarm this opens it. From a notification's button Android (12 and later) lets no app open
    // anything, and says nothing about it: the link is then one more tap away.
    runCatching { context.startActivity(open) }
    linkNotice(title, label, open)
  }

  @SuppressLint("MissingPermission") // checked by canPost
  private fun linkNotice(title: String, label: String, open: Intent) {
    if (!CocoNotifier.canPost(context)) return
    val n = NotificationCompat.Builder(context, CocoAlarms.CHANNEL_REMINDER)
      .setSmallIcon(R.drawable.ic_stat_push)
      .setColor(HubBrand.notificationColor)
      .setContentTitle("Tap to ${label.lowercase()}")
      .setContentText(title)
      .setContentIntent(PendingIntent.getActivity(context, LINK_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
      .setSilent(true)
      .setAutoCancel(true)
      .setTimeoutAfter(5 * 60_000L)
      .build()
    NotificationManagerCompat.from(context).notify("link", LINK_ID, n)
  }

  private companion object {
    const val LINK_ID = 2
  }
}

/** Where the other Coco apps leave their reminders. */
class RingProvider : AppLinkProvider() {
  override suspend fun answer(context: Context, caller: String, method: String, body: String): String? = when (method) {
    AppLink.EXCHANGE -> {
      val answer = HubApp.of(context).reminders.exchange(caller, LinkJson.decodeFromString(Exchange.serializer(), body))
      // Before the answer: afterwards Android may put this app to sleep, with the alarm not set.
      CocoAlarms.refresh()
      LinkJson.encodeToString(Exchanged.serializer(), answer)
    }
    AppLink.SNOOZE -> {
      val s = LinkJson.decodeFromString(Snooze.serializer(), body)
      CocoAlarms.snooze(AppReminders.key(caller, s.id, s.dueAt))
      ""
    }
    else -> null
  }
}

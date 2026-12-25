package app.coco.calendar

import android.app.Application
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import app.coco.calendar.alarm.AppReminders
import app.coco.calendar.alarm.calendarAlarms
import app.coco.calendar.data.CalendarApi
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Registration
import app.coco.calendar.data.SyncEngine
import app.coco.calendar.data.SyncWorker
import app.coco.calendar.data.WakeWorker
import app.coco.calendar.data.refreshAll
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.InstallationId
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "calendar"

class CalendarApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app (this phone's id on the server). */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "calendar") }

  val api: CalendarApi by lazy { CalendarApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }

  private val db by lazy { LocalDb.open(this) }

  /** Everything the screens and the alarms read, on this phone. */
  val repo: CalendarRepository by lazy { CalendarRepository(db) }
  val sync: SyncEngine by lazy { SyncEngine(repo, onBadRow = { CrashReporter.record(this, it) }) { api } }

  /** [refreshAll], which goes on when the screen that asked is left. */
  suspend fun refresh(): String? = scope.async { refreshAll(api::refresh, sync::sync) }.await()

  /** What other Coco apps want rung. */
  val appReminders: AppReminders by lazy { AppReminders(this) }

  val registration: Registration by lazy { Registration({ api }, kv, { InstallationId.of(this) }, { CocoPush.token() }, { CocoAuth.account.isSignedIn }) }

  /** A link, notification or file waiting to be shown. Whoever shows it sets it to null. Outlives a sign-in and a rotation. */
  val incoming = MutableStateFlow<Incoming?>(null)

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, CalendarBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  @OptIn(FlowPreview::class)
  override fun onCreate() {
    super.onCreate()
    val safeMode = CrashReporter.crashedRecently(this)
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = CalendarBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    CocoAlarms.install(this, calendarAlarms(this, { repo }, { db }, appReminders, scope, onDone = { SyncWorker.request(this) }, onNext = { if (registration.wakeChanged(it)) WakeWorker.request(this) }))
    // Notices from the server (the test notification) use core:push's notifier.
    CocoNotifier.install(
      this,
      ItemApp(
        app = APP_ID,
        name = CalendarBrand.appName,
        channel = CocoAlarms.CHANNEL_REMINDER,
        channelName = "Event reminders",
        fallbackTitle = "Calendar",
        smallIcon = R.drawable.ic_stat_calendar,
        actions = NoItemActions,
        peek = MainActivity::class.java,
        color = CalendarBrand.notificationColor,
      ),
    )
    CocoPush.init(this, CalendarPush, safeMode = safeMode)
    SyncWorker.schedulePeriodic(this)

    scope.launch {
      account.state.collect {
        when (it) {
          is AccountState.SignedOut -> {
            repo.clear()
            registration.forget()
            NotificationManagerCompat.from(this@CalendarApp).cancelAll()
            CocoAlarms.refresh()
          }
          // Every start (and every sign-in): the server gets this phone's push token and zone, and the data is synced.
          is AccountState.SignedIn -> {
            repo.load()
            runCatching { registration.register() }
            runCatching { sync.sync() }
            runCatching { registration.sendWake() }
          }
          else -> Unit
        }
      }
    }
    // Whatever changes the data (an edit, a sync) can change what rings and when: look again, and sync what is new.
    scope.launch {
      repo.state.debounce(300).collect {
        CocoAlarms.refresh()
        if (account.isSignedIn && !repo.dirty(1).isEmpty) SyncWorker.request(this@CalendarApp)
      }
    }
  }
}

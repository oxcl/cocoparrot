package app.coco.calendar

import android.app.Application
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import app.coco.calendar.alarm.AppReminders
import app.coco.calendar.alarm.calendarAlarms
import app.coco.calendar.data.CalendarApi
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Owner
import app.coco.calendar.data.Registration
import app.coco.calendar.data.SyncEngine
import app.coco.calendar.data.SyncWorker
import app.coco.calendar.data.WakeWorker
import app.coco.calendar.data.refreshAll
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.CloudSync
import app.coco.core.common.CrashReporter
import app.coco.core.common.InstallationId
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoItemActions
import app.coco.core.push.NoPush
import app.coco.core.push.socket.SocketTransport
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "calendar"

/** How long signing out waits for what is still to be sent. */
private const val SEND_MS = 15_000L

class CalendarApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app (this phone's id on the server). */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "calendar") }

  val api: CalendarApi by lazy { CalendarApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }

  private val db by lazy { LocalDb.open(this) }

  /** Everything the screens and the alarms read, on this phone. */
  val repo: CalendarRepository by lazy { CalendarRepository(db) }
  val sync: SyncEngine by lazy { SyncEngine(repo, ::owner, onBadRow = { CrashReporter.record(this, it) }) { api } }

  /** Who is signed in, and where: every server counts its accounts from 1. */
  private fun owner(): Owner? = CocoAuth.account.user?.let { Owner("${it.id}@${CocoAuth.account.servers.authUrl}", it.username) }

  /** Somebody is signed in, and the data here is another's. */
  fun isAnothers(theirs: Owner?): Boolean = theirs != null && owner().let { it != null && it.key != theirs.key }

  /** [refreshAll], which goes on when the screen that asked is left. Without an account everything is here. */
  suspend fun refresh(): String? = if (!CocoAuth.account.isSignedIn) null else scope.async { refreshAll(api::refresh, sync::sync) }.await()

  private suspend fun leave(keep: Boolean) {
    sync.leave(keep)
    if (!keep) NotificationManagerCompat.from(this).cancelAll()
  }

  /** The person signs out, and their data stays on this phone or goes from it. Leaving the screen doesn't stop it halfway. */
  suspend fun signOut(remove: Boolean) = scope.launch {
    // What wasn't sent yet, if there is a connection.
    withTimeoutOrNull(SEND_MS) { runCatching { sync.sync() } }
    registration.signOut { CocoAuth.account.signOut() }
    CloudSync.shared.forget()
    leave(keep = !remove)
  }.join()

  /** The data of the account before is added to the one that is signed in now, or goes. */
  suspend fun takeOver(keep: Boolean) = scope.launch {
    leave(keep)
    SyncWorker.request(this@CalendarApp)
  }.join()

  /** Signed in to the wrong account: out again, and what is on the phone stays the other account's. */
  suspend fun cancelSignIn() = scope.launch {
    registration.signOut { CocoAuth.account.signOut() }
    CloudSync.shared.forget()
  }.join()

  /** What other Coco apps want rung. */
  val appReminders: AppReminders by lazy { AppReminders(this) }

  val registration: Registration by lazy { Registration(this, { api }, kv, { InstallationId.of(this) }, { CocoAuth.account.isSignedIn }) }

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
    CocoPush.init(this, CalendarPush, own = pushTransports(account), safeMode = safeMode)
    SyncWorker.schedulePeriodic(this)

    CloudSync.init(this, account, APP_ID).check()
    scope.launch {
      repo.begin()
      account.state.collect {
        when (it) {
          // At every start without an account too: the data stays (only signing out can remove it, [signOut]).
          is AccountState.SignedOut -> registration.forget()
          // Every start (and every sign-in): the server hears how to reach this phone and its zone, and the data is synced.
          is AccountState.SignedIn -> {
            runCatching { registration.register() }
            runCatching { sync.sync() }
            runCatching { registration.sendWake() }
          }
        }
      }
    }
    // Whatever changes the data (an edit, a sync) can change what rings and when: look again, and sync what is new.
    scope.launch {
      repo.state.debounce(300).collect {
        CocoAlarms.refresh()
        if (account.isSignedIn && repo.hasUnsent()) SyncWorker.request(this@CalendarApp)
      }
    }
  }

  /** The ways of the app itself; Google push and other apps that receive (Coco Push) are modules. */
  private fun pushTransports(account: CocoAccount) = listOf(
    SocketTransport(
      appName = CalendarBrand.appName,
      smallIcon = R.drawable.ic_stat_calendar,
      serverUrl = { account.servers.serverUrl },
      path = "/api/v1/push/socket",
      auth = account,
      signedIn = { account.isSignedIn },
      news = "changes",
    ),
    NoPush(
      "Nothing stays running. The phone syncs when you open the app and every hour; until then, what you changed elsewhere isn't here.",
      now = "Checking every hour",
    ),
  )
}

package app.coco.pills

import android.app.Application
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.InstallationId
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoPush
import app.coco.core.push.socket.SocketTransport
import app.coco.core.handover.CalendarReminders
import app.coco.pills.data.LocalDb
import app.coco.pills.data.PillReminders
import app.coco.pills.data.PillsApi
import app.coco.pills.data.PillsRepository
import app.coco.pills.data.Registration
import app.coco.pills.data.SyncEngine
import app.coco.pills.data.SyncWorker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "pills"

class PillsApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app (this phone's id on the server). */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "pills") }

  val api: PillsApi by lazy { PillsApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }

  private val db by lazy { LocalDb.open(this) }

  /** Everything the screens and the reminders read: pills, doses, stock, on this phone. */
  val repo: PillsRepository by lazy { PillsRepository(db) }
  val registration: Registration by lazy { Registration(this, { api }, kv, { InstallationId.of(this) }, { CocoAuth.account.isSignedIn }) }
  val sync: SyncEngine by lazy { SyncEngine(repo) { api } }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, PillsBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  @OptIn(FlowPreview::class)
  override fun onCreate() {
    super.onCreate()
    val safeMode = CrashReporter.crashedRecently(this)
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = PillsBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    CalendarReminders.install(this, PillReminders({ repo }, onAnswered = { SyncWorker.request(this) }))
    // Notices from the server (the test notification) use core:push's notifier.
    CocoNotifier.install(
      this,
      ItemApp(
        app = APP_ID,
        name = PillsBrand.appName,
        channel = "notices",
        channelName = "Notices",
        fallbackTitle = "Pills",
        smallIcon = R.drawable.ic_stat_pill,
        actions = NoItemActions,
        peek = MainActivity::class.java,
        color = PillsBrand.notificationColor,
      ),
    )
    CocoPush.init(this, PillsPush, own = pushTransports(account), safeMode = safeMode)
    SyncWorker.schedulePeriodic(this)

    scope.launch {
      account.state.collect {
        when (it) {
          is AccountState.SignedOut -> {
            repo.clear()
            registration.forget()
            NotificationManagerCompat.from(this@PillsApp).cancelAll()
            CalendarReminders.publish()
          }
          // Every start (and every sign-in): the server hears how to reach this phone and its zone, and the data is synced.
          is AccountState.SignedIn -> {
            runCatching { registration.register() }
            runCatching { sync.sync() }
          }
          else -> Unit
        }
      }
    }
    // Whatever changes the data (a tap, a sync, a refill) can change what rings and when: tell Calendar, and sync what is new.
    scope.launch {
      repo.state.drop(0).debounce(300).collect {
        CalendarReminders.publish()
        if (account.isSignedIn && !repo.dirty(1).isEmpty) SyncWorker.request(this@PillsApp)
      }
    }
  }

  /** The ways every build has; Google push comes with the build that includes it. */
  private fun pushTransports(account: CocoAccount) = listOf(
    SocketTransport(
      appName = PillsBrand.appName,
      smallIcon = R.drawable.ic_stat_pill,
      serverUrl = { account.servers.serverUrl },
      path = "/api/v1/push/socket",
      auth = account,
      signedIn = { account.isSignedIn },
      news = "changes",
    ),
    NoPush(
      "Nothing stays running. The phone syncs when you open the app and every few hours; until then, a dose you " +
        "answered on another device can still ring here.",
      now = "Checking every few hours",
    ),
  )
}

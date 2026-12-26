package app.coco.pills

import android.app.Application
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import app.coco.core.auth.AccountState
import app.coco.core.auth.AuthUser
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
import app.coco.core.handover.CalendarReminders
import app.coco.pills.data.KeepUpWorker
import app.coco.pills.data.LocalDb
import app.coco.pills.data.Owner
import app.coco.pills.data.PillReminders
import app.coco.pills.data.PillsApi
import app.coco.pills.data.PillsRepository
import app.coco.pills.data.Registration
import app.coco.pills.data.SyncEngine
import app.coco.pills.data.SyncWorker
import app.coco.pills.data.accountKey
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
  val sync: SyncEngine by lazy { SyncEngine(repo, { CocoAuth.account.user?.let { Owner(keyOf(it), it.username) } }) { api } }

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
    CloudSync.init(this, account, APP_ID).check()
    CalendarReminders.install(this, PillReminders { repo })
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
    KeepUpWorker.schedule(this)

    scope.launch {
      account.state.collect {
        when (it) {
          // Never signed in, signed out, or signed out by the server: the pills stay in every case (docs/OPEN.md).
          is AccountState.SignedOut -> registration.forget()
          // Every start (and every sign-in): the server hears how to reach this phone and its zone, and the data is synced.
          is AccountState.SignedIn -> {
            runCatching { registration.register() }
            runCatching { sync.sync() }
          }
        }
      }
    }
    // Whatever changes the data (a tap here or in Calendar, a sync, a refill) can change what rings and when: tell Calendar, and sync what is new.
    scope.launch {
      repo.state.drop(0).debounce(300).collect {
        CalendarReminders.publish()
        if (account.isSignedIn && !repo.dirty(1).isEmpty) SyncWorker.request(this@PillsApp)
      }
    }
  }

  /** Whose the data of [user] is, on this server. */
  fun keyOf(user: AuthUser) = accountKey(CocoAuth.account.servers.authUrl, user.id)

  /** Whether something changed here that the server hasn't heard of. */
  suspend fun unsent(): Boolean = withContext(Dispatchers.IO) { !repo.dirty(1).isEmpty }

  /**
   * Signs out. [keep]: the pills stay, as this phone's own; false: they go; null: they stay whose they are (of another
   * account than the one signing out).
   */
  suspend fun signOut(keep: Boolean?) {
    // What wasn't sent yet, before it goes.
    if (keep == false) withTimeoutOrNull(10_000) { runCatching { sync.sync() } }
    registration.signOut {
      sync.between {
        CocoAuth.account.signOut()
        CloudSync.shared.forget()
        when (keep) {
          true -> repo.release()
          false -> repo.clear()
          null -> Unit
        }
      }
    }
    NotificationManagerCompat.from(this).cancelAll()
  }

  /** The account that signed in gets the pills of the one before ([keep]), or starts without them. */
  suspend fun takeOver(keep: Boolean) {
    sync.between { if (keep) repo.release() else repo.clear() }
    SyncWorker.request(this)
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

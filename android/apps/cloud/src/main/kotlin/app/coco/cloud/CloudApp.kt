package app.coco.cloud

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationManagerCompat
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.auth.KeystoreTokenCipher
import app.coco.core.auth.SealedStore
import app.coco.core.common.CrashReporter
import app.coco.core.common.InstallationId
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.items.CocoItem
import app.coco.core.network.CocoHttp
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoItemActions
import app.coco.core.push.PushHandler
import app.coco.core.push.PushMessage
import app.coco.core.push.socket.SocketTransport
import app.coco.cloud.alarm.AppReminders
import app.coco.cloud.alarm.cloudAlarms
import app.coco.cloud.cloudflare.ChatGptSignIn
import app.coco.cloud.cloudflare.CloudLogin
import app.coco.cloud.cloudflare.Cloudflare
import app.coco.cloud.server.CloudServer
import app.coco.cloud.server.CloudflareApi
import app.coco.cloud.server.NotSignedInException
import app.coco.cloud.server.ServerReleases
import app.coco.cloud.data.KeepUpWorker
import app.coco.cloud.data.PushApi
import app.coco.cloud.data.ReceivedApps
import app.coco.cloud.data.Registration
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "cloud"

/** Where on the server its phones are looked after (workers/push). */
private const val PLACE = "push"

/**
 * Coco Cloud: what all Coco apps on a phone need and none of them should own (docs/coco/PLAN.md). The sign-in at Cloudflare
 * ([cloudflare]); the server itself, which it installs, updates and sets ([server]); their reminders ([reminders]), rung without an account or a connection; and their notifications, received over its own connection to the person's server, or through
 * Google with the person's own Firebase project (the `full` build).
 */
open class CloudApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  val api: PushApi by lazy { PushApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  val apps: ReceivedApps by lazy {
    ReceivedApps(SharedPreferencesStore(this, "apps"), { api }, { CocoAuth.account.servers.serverUrl }, { CocoAuth.account.isSignedIn }, AndroidAppMessenger(this), repair = { KeepUpWorker.soon(this) })
  }
  val registration: Registration by lazy { Registration(this, { api }, apps, SharedPreferencesStore(this, "wake"), { InstallationId.of(this) }, { CocoAuth.account.isSignedIn }) }

  /** What the apps want rung. */
  val reminders: AppReminders by lazy { AppReminders(this) }

  /** Their ChatGPT plan, for AI. */
  val chatGpt: ChatGptSignIn by lazy { ChatGptSignIn(CocoHttp.engine(), scope) }

  /** Set up in [onCreate]. */
  lateinit var cloudflare: Cloudflare
    private set

  lateinit var server: CloudServer
    private set

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, CloudBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = CloudBrand.appName,
        debug = BuildConfig.DEBUG,
        place = PLACE,
      ),
    )
    // First of all, and whatever becomes of the rest: nothing it needs is on a server.
    CocoAlarms.install(this, cloudAlarms(this, reminders, scope, onNext = { if (registration.wakeChanged(it)) KeepUpWorker.wake(this) }))
    CocoAlarms.requestRefresh()
    val engine = CocoHttp.engine()
    cloudflare = cloudflare(engine)
    server = CloudServer(
      account, cloudflare, ServerReleases.onGitHub(),
      SealedStore(SharedPreferencesStore(this, "server"), KeystoreTokenCipher()),
      scope, engine, "${Build.MANUFACTURER} ${Build.MODEL}",
    )
    server.start()
    CocoNotifier.install(
      this,
      ItemApp(
        app = APP_ID,
        name = CloudBrand.appName,
        channel = "notices",
        channelName = "Notices",
        fallbackTitle = CloudBrand.appName,
        smallIcon = R.drawable.ic_stat_push,
        actions = NoItemActions,
        peek = MainActivity::class.java,
        color = CloudBrand.notificationColor,
      ),
    )
    val socket = SocketTransport(
      appName = CloudBrand.appName,
      smallIcon = R.drawable.ic_stat_push,
      serverUrl = { account.servers.serverUrl },
      path = "/api/v1/push/socket",
      auth = account,
      signedIn = { account.isSignedIn },
      news = "notifications of your apps",
    )
    CocoPush.init(this, Handler, own = listOf(socket), safeMode = CrashReporter.crashedRecently(this))
    // What works without anything more; Google's push is chosen once there is a Firebase project for it.
    if (CocoPush.choice.value == null) CocoPush.choose(this, socket.id)
    KeepUpWorker.schedule(this)
    scope.launch {
      account.state.collect { if (it is AccountState.SignedIn) register() else registration.signedOut() }
    }
  }

  private fun cloudflare(engine: HttpClientEngine): Cloudflare {
    val store = SealedStore(SharedPreferencesStore(this, "cloudflare"), KeystoreTokenCipher())
    val login = CloudLogin(store, engine, packageName)
    val api = CloudflareApi({ login.token() ?: throw NotSignedInException() }, engine)
    return Cloudflare(login, store, scope, api::accounts) {
      server.setUp()
      server.settled()
      server.state.first { !it.asksAi }
      CocoAuth.account.isSignedIn
    }
  }

  /** Now, or as soon as there is a connection. */
  suspend fun register() {
    runCatching { registration.register() }.onFailure { KeepUpWorker.soon(this) }
  }

  suspend fun signOut() {
    registration.signOut { CocoAuth.account.signOut() }
    server.forget()
    NotificationManagerCompat.from(this).cancelAll()
  }

  private object Handler : PushHandler {
    override fun onItem(context: Context, item: CocoItem) = Unit

    /** An alarm is due, in case the phone slept through it: held until it rings, before Android lets the app sleep again. */
    override fun onSync(context: Context, app: String) {
      if (Looper.getMainLooper().isCurrentThread) CocoAlarms.requestRefresh() else runBlocking { withTimeoutOrNull(HOLD_MS) { CocoAlarms.refresh() } }
    }

    override fun onRegistrationChanged(context: Context) = of(context).run { scope.launch { register() } }.let {}

    /** `kind=web`: a message for one of the apps, sealed for it. Called off the main thread, and done when this returns. */
    override fun onOther(context: Context, message: PushMessage.Other): Boolean {
      if (message.kind != "web") return false
      val to = message.data["to"] ?: return false
      val body = Base64.decode(message.data["body"] ?: return false, Base64.URL_SAFE)
      return runBlocking { of(context).apps.message(to, body) }
    }
  }

  companion object {
    /** Google gives an app about 10 seconds for a message. */
    private const val HOLD_MS = 8_000L

    fun of(context: Context): CloudApp = context.applicationContext as CloudApp
  }
}

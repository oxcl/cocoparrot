package app.coco.push

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.core.app.NotificationManagerCompat
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.CloudSync
import app.coco.core.common.CrashReporter
import app.coco.core.common.InstallationId
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.items.CocoItem
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoItemActions
import app.coco.core.push.PushHandler
import app.coco.core.push.PushMessage
import app.coco.core.push.socket.SocketTransport
import app.coco.push.data.KeepUpWorker
import app.coco.push.data.PushApi
import app.coco.push.data.ReceivedApps
import app.coco.push.data.Registration
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "push"

/**
 * Receives for the other apps on the phone (docs/OPEN.md §4): over its own connection to the person's server, or through
 * Google with their own Firebase project (the `full` build).
 */
open class PushApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  val api: PushApi by lazy { PushApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  val apps: ReceivedApps by lazy {
    ReceivedApps(SharedPreferencesStore(this, "apps"), { api }, { CocoAuth.account.servers.serverUrl }, { CocoAuth.account.isSignedIn }, AndroidAppMessenger(this), repair = { KeepUpWorker.soon(this) })
  }
  val registration: Registration by lazy { Registration(this, { api }, apps, { InstallationId.of(this) }, { CocoAuth.account.isSignedIn }) }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, PushBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = PushBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    CloudSync.init(this, account, APP_ID).check()
    CocoNotifier.install(
      this,
      ItemApp(
        app = APP_ID,
        name = PushBrand.appName,
        channel = "notices",
        channelName = "Notices",
        fallbackTitle = PushBrand.appName,
        smallIcon = R.drawable.ic_stat_push,
        actions = NoItemActions,
        peek = MainActivity::class.java,
        color = PushBrand.notificationColor,
      ),
    )
    val socket = SocketTransport(
      appName = PushBrand.appName,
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

  /** Now, or as soon as there is a connection. */
  suspend fun register() {
    runCatching { registration.register() }.onFailure { KeepUpWorker.soon(this) }
  }

  suspend fun signOut() {
    registration.signOut {
      CocoAuth.account.signOut()
      CloudSync.shared.forget()
    }
    NotificationManagerCompat.from(this).cancelAll()
  }

  private object Handler : PushHandler {
    override fun onItem(context: Context, item: CocoItem) = Unit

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
    fun of(context: Context): PushApp = context.applicationContext as PushApp
  }
}

package app.coco.messenger

import android.app.Application
import android.content.Context
import android.util.Log
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.CloudSync as OwnServer
import app.coco.core.common.CrashReporter
import app.coco.core.push.CocoPush
import app.coco.core.push.NoPush
import app.coco.core.push.socket.SocketTransport
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.MessengerPush
import app.coco.messenger.data.Contacts
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.sms.Scheduled
import app.coco.messenger.sms.Trash
import app.coco.messenger.data.PrefsStore
import app.coco.core.ui.AppLock
import app.coco.core.ui.Looks
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "CocoApp"

class CocoApp : Application() {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, MessengerBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  /** Started right after a crash: skip optional startup work (Firebase) so the app can open. */
  var safeMode = false
    private set

  override fun onCreate() {
    super.onCreate()
    safeMode = CrashReporter.crashedRecently(this)
    Looks.init(this)
    AppLock.init(this)
    PrefsStore.init(this)
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = "messenger",
        appName = MessengerBrand.appName,
        debug = BuildConfig.DEBUG,
      ),
    )
    OwnServer.init(this, account, "messenger").check()
    MessengerItems.install(this)
    scope.launch { Looks.current.map { it.accent }.distinctUntilChanged().drop(1).collect { MessengerItems.install(this@CocoApp) } } // in the chosen colour
    CocoPush.init(this, MessengerPush, own = pushTransports(account), safeMode = safeMode)
    Cloud.init(this)
    Contacts.start(this)
    CloudSync.schedulePeriodic(this)
    scope.launch {
      Scheduled.sendDue(this@CocoApp) // and the alarm for the next one
      Trash.empty(this@CocoApp)
    }
    uploadCrashesNow()
    // Signed out (by the server, or no tokens at all, e.g. a restored backup): this phone's registration goes too, but nothing
    // that is kept on it: Cloud.disconnect is what the person does.
    scope.launch {
      account.state.collect { if (it is AccountState.SignedOut && CloudConfig(this@CocoApp).isRegistered) Cloud.forgetRegistration(this@CocoApp, ended = true) }
    }
    // Every start: make sure the server knows how to reach this phone.
    if (account.isSignedIn) CloudSync.sendPush(this)
    // Closed in the middle of signing in.
    if (account.isSignedIn && !CloudConfig(this).isRegistered) scope.launch { runCatching { Cloud.connect(this@CocoApp) }.onFailure { Log.w(TAG, "Couldn't finish signing in", it) } }
  }

  /** The ways of the app itself; Coco Cloud is a module (core:push-unified). */
  private fun pushTransports(account: CocoAccount) = listOf(
    SocketTransport(
      appName = MessengerBrand.appName,
      smallIcon = R.drawable.ic_stat_message,
      serverUrl = { account.servers.serverUrl },
      path = "/api/device/push/socket",
      auth = account,
      signedIn = { account.isSignedIn },
    ),
    NoPush(
      "Nothing stays running. The phone asks your server about every 15 minutes, so texts you send from the web " +
        "go out late, and new texts on your other phones don't notify you here.",
    ),
  )

  /** Send saved crash reports straight away (the app may crash again before WorkManager runs). */
  private fun uploadCrashesNow() {
    if (!CloudConfig(this).isRegistered) return
    val pending = CrashReporter.pending(this)
    if (pending.isEmpty()) return
    scope.launch {
      runCatching {
        val api = Cloud.api(this@CocoApp)
        pending.forEach {
          api.reportCrash(it.readText())
          CrashReporter.markUploaded(it)
        }
      }.onFailure {
        Log.w(TAG, "Crash upload failed, queueing", it)
        CloudSync.uploadCrashes(this@CocoApp)
      }
    }
  }
}

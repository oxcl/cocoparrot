package app.coco.cloud

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import app.coco.core.push.UnifiedPush
import app.coco.cloud.data.AppMessenger
import app.coco.cloud.data.ReceivedApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** What apps ask of Coco (UnifiedPush). */
class DistributorReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action
    if (action != UnifiedPush.REGISTER && action != UnifiedPush.UNREGISTER) return // MESSAGE_ACK: nothing is sent twice
    val token = intent.getStringExtra(UnifiedPush.TOKEN)?.takeIf { it.length in 1..200 } ?: return
    val packageName = UnifiedPush.sender(this, intent) ?: return Unit.also { Log.w("CocoCloudApp", "An app asked without saying who it is") }
    val app = CloudApp.of(context)
    val pending = goAsync()
    app.scope.launch {
      try {
        // Android gives a receiver ten seconds.
        withTimeoutOrNull(9_000) {
          if (action == UnifiedPush.REGISTER) app.apps.register(packageName, token) else app.apps.unregister(packageName, token)
        }
      } finally {
        pending?.finish()
      }
    }
  }
}

/** Which app is the phone's default for UnifiedPush: an app that opens this link learns that it is this one. */
class LinkActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (intent.data != null && callingPackage != null) setResult(RESULT_OK, UnifiedPush.identify(this, Intent())) else setResult(RESULT_CANCELED)
    finish()
  }
}

class AndroidAppMessenger(private val context: Context) : AppMessenger {
  private fun send(packageName: String, action: String, token: String, extras: Intent.() -> Unit = {}) = context.sendBroadcast(
    Intent(action).setPackage(packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra(UnifiedPush.TOKEN, token).apply(extras),
  )

  override fun isInstalled(packageName: String) = runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

  override fun endpoint(app: ReceivedApp, url: String) =
    send(app.packageName, UnifiedPush.NEW_ENDPOINT, app.token) { putExtra(UnifiedPush.ENDPOINT, url); putExtra(UnifiedPush.ID, UUID.randomUUID().toString()) }

  override fun failed(packageName: String, token: String, reason: String) =
    send(packageName, UnifiedPush.REGISTRATION_FAILED, token) { putExtra(UnifiedPush.REASON, reason) }

  override fun unregistered(app: ReceivedApp) = send(app.packageName, UnifiedPush.UNREGISTERED, app.token)

  override fun message(app: ReceivedApp, bytes: ByteArray) {
    raise(app.packageName)
    send(app.packageName, UnifiedPush.MESSAGE, app.token) { putExtra(UnifiedPush.BYTES, bytes); putExtra(UnifiedPush.ID, UUID.randomUUID().toString()) }
  }

  /** For five seconds the app counts as in use, so that it may fetch and show what the message is about. */
  private fun raise(packageName: String) {
    val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
      override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
    // Unbound also when the bind was refused, as Android asks for.
    runCatching { context.bindService(Intent(UnifiedPush.RAISE_TO_FOREGROUND).setPackage(packageName), connection, Context.BIND_AUTO_CREATE) }
      .onFailure { Log.w("CocoCloudApp", "Couldn't raise $packageName", it) }
    Handler(Looper.getMainLooper()).postDelayed({ runCatching { context.unbindService(connection) } }, 5_000)
  }
}

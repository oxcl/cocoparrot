package app.coco.core.push.socket

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.webSocketUrl
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushRequest
import app.coco.core.push.PushStatus
import app.coco.core.push.PushTransport
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Always connected": the app itself keeps a WebSocket open to its server, in a foreground service that is always
 * there ([PushSocketService]). Needs nothing from Google. [serverUrl] is read for each connection, [path] is the socket's
 * path on it, [smallIcon] is the icon of the permanent notification, and [news] is what arrives, as the texts name it.
 */
class SocketTransport(
  private val appName: String,
  val smallIcon: Int,
  private val serverUrl: () -> String,
  private val path: String,
  private val auth: BearerTokenProvider,
  private val signedIn: () -> Boolean,
  internal val news: String = "messages",
) : PushTransport {
  override val id = "socket"
  override val title = "Always connected"
  override val summary = "The app stays connected to your server itself, without Google. It always runs in the background, shows a small permanent notification and uses a little more battery."
  override val rank = 50

  private val _status = MutableStateFlow(OFF)
  override val status: StateFlow<PushStatus> = _status

  /** Whether the service should be there; it looks at this itself, as Android may start it again on its own. */
  @Volatile internal var wanted = false
    private set

  private val http: HttpClient by lazy { CocoHttp.client(serverUrl, auth = auth, websockets = true) }

  override suspend fun registration(context: Context) = PushRegistration(id)

  override fun start(context: Context) {
    wanted = true
    if (PushSocketService.isRunning) return PushSocketService.nudge()
    report(PushLink.Connecting)
    try {
      ContextCompat.startForegroundService(context, Intent(context, PushSocketService::class.java))
    } catch (e: IllegalStateException) {
      // Android 12+ doesn't let an app in the background start this (ForegroundServiceStartNotAllowedException).
      refusedStart(e)
    } catch (e: SecurityException) {
      refusedStart(e)
    }
  }

  internal fun refusedStart(e: Exception) {
    Log.w(TAG, "Android refused to start the connection now", e)
    _status.value = PushStatus("Android stopped the connection. It starts again when you open $appName.", ok = false)
  }

  override fun stop(context: Context) {
    wanted = false
    // Only a service that runs is told; one that is still starting sees `wanted` and ends itself. (Stopping it before it
    // came to the foreground would crash the app.)
    PushSocketService.finish()
    _status.value = OFF
  }

  internal fun report(link: PushLink) {
    _status.value = when (link) {
      PushLink.Connected -> PushStatus("Connected")
      PushLink.Connecting -> PushStatus("Connecting…", ok = false)
      PushLink.WaitingForNetwork -> PushStatus("Waiting for network", ok = false)
      PushLink.ServerUnreachable -> PushStatus("Can't reach the server, trying again", ok = false)
    }
  }

  internal fun connection(context: Context, network: StateFlow<Long?>, stayAwake: (Long) -> Unit) = PushConnection(
    dialer = webSocketDialer(http) { webSocketUrl(serverUrl().trimEnd('/') + path) },
    network = network,
    seen = SeenIds(store(context)),
    stayAwake = stayAwake,
    onUnknown = { CocoPush.registrationChanged(context, id) },
    // A message the app fails on is still done: sent again, it would only fail again.
    handle = { data -> runCatching { CocoPush.dispatch(context, data) }.onFailure { Log.e(TAG, "Couldn't handle a message", it) } },
  )

  private fun store(context: Context): KeyValueStore = SharedPreferencesStore(context, "coco_push_socket")

  /** While the phone lies still, Android lets only apps exempt from battery optimisation use the network. */
  @SuppressLint("BatteryLife") // the one kind of app this request is for: a connection of its own instead of push
  override fun request(context: Context): PushRequest? {
    // Without an account there is no connection to keep: asked once somebody is signed in.
    if (!signedIn()) return null
    if (context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) return null
    val xiaomi = Build.MANUFACTURER.lowercase() in listOf("xiaomi", "redmi", "poco")
    return PushRequest(
      title = "Keep the connection while the phone rests",
      text = "Android cuts off apps after the phone has been lying still for a while, and $news would arrive late. " +
        "Let $appName run without battery optimisation to stay connected." +
        if (xiaomi) "\n\nOn this phone, also turn on Autostart for $appName in the phone's settings." else "",
      button = "Allow",
      intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
    )
  }

  private companion object {
    const val TAG = "SocketTransport"
    val OFF = PushStatus("Off", ok = false)
  }
}

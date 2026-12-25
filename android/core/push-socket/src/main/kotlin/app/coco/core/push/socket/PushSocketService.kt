package app.coco.core.push.socket

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val TAG = "PushSocketService"
private const val CHANNEL = "push_connection"
private const val NOTIFICATION_ID = 0xC0C2

/** The most often Android wakes a sleeping phone for one app. */
private const val CHECK_EVERY_MS = 9 * 60_000L

/**
 * Holds the one connection of [SocketTransport] while the app is not on screen, with a quiet permanent notification
 * (Android wants one, and it says honestly whether the phone is connected). Everything about the connection itself is
 * [PushConnection].
 */
class PushSocketService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val network = MutableStateFlow<Long?>(null)
  private var connection: PushConnection? = null

  private val wakeLock by lazy {
    getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "coco:push").apply { setReferenceCounted(false) }
  }

  private val networks = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(n: Network) {
      network.value = n.networkHandle
    }

    override fun onLost(n: Network) {
      if (network.value == n.networkHandle) network.value = null
    }

    override fun onBlockedStatusChanged(n: Network, blocked: Boolean) {
      if (blocked) onLost(n) else onAvailable(n)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  /** Also called when Android starts the service again after ending the app for memory ([START_STICKY]). */
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val transport = CocoPush.transport("socket") as? SocketTransport
    val shown = toForeground(transport)
    if (transport == null || !transport.wanted || !shown) {
      stopSelf()
      return START_NOT_STICKY
    }
    if (connection == null) connect(transport)
    return START_STICKY
  }

  private fun toForeground(transport: SocketTransport?): Boolean = try {
    CocoNotifier.channel(this, CHANNEL, "Connection to the server", NotificationManager.IMPORTANCE_LOW)
    ServiceCompat.startForeground(
      this, NOTIFICATION_ID, notification(transport, transport?.status?.value?.text.orEmpty()),
      if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
    )
    true
  } catch (e: IllegalStateException) {
    // Started again by Android in the background, where it may not come to the foreground.
    transport?.refusedStart(e)
    false
  }

  private fun connect(transport: SocketTransport) {
    running = this
    val connectivity = getSystemService(ConnectivityManager::class.java)
    network.value = connectivity.activeNetwork?.networkHandle
    connectivity.registerDefaultNetworkCallback(networks)
    val c = transport.connection(applicationContext, network) { ms -> wakeLock.acquire(ms) }
    connection = c
    scope.launch {
      c.link.collect {
        transport.report(it)
        val text = transport.status.value.text
        if (connection === c) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(transport, text))
      }
    }
    scope.launch {
      c.run()
      Log.i(TAG, "The server ended this phone's registration")
      CocoPush.dropped(applicationContext, transport.id)
      finish() // this connection is over either way; the next start makes a new one
    }
    scheduleCheck()
  }

  private fun notification(transport: SocketTransport?, state: String): Notification {
    val open = packageManager.getLaunchIntentForPackage(packageName)
      ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
    return NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(transport?.smallIcon ?: applicationInfo.icon)
      .setContentTitle(state.ifEmpty { "Connecting…" })
      .setContentText(transport?.let { "Listening for new ${it.news}" })
      .setContentIntent(open)
      .setOngoing(true)
      .setSilent(true)
      .setShowWhen(false)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .build()
  }

  /** Timers stand still while the phone sleeps; this alarm wakes it now and then to see if the connection is alive. */
  private fun scheduleCheck() = getSystemService(AlarmManager::class.java)
    .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_EVERY_MS, checkIntent(this))

  private fun check() {
    wakeLock.acquire(PushConnection.PONG_WITHIN_MS + 5_000)
    connection?.check()
    scheduleCheck()
  }

  private fun finish() {
    if (running === this) running = null // so that a start right after this makes a new one
    getSystemService(AlarmManager::class.java).cancel(checkIntent(this))
    stopSelf()
  }

  override fun onDestroy() {
    if (connection != null) getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networks)
    connection = null
    if (running === this) running = null
    scope.cancel()
    if (wakeLock.isHeld) wakeLock.release()
    super.onDestroy()
  }

  companion object {
    @Volatile private var running: PushSocketService? = null

    internal val isRunning get() = running != null

    /** Connects at once instead of at the next try, or sees whether the connection is alive. */
    internal fun nudge() {
      running?.connection?.check()
    }

    internal fun finish() {
      running?.finish()
    }

    /** The alarm: checks the connection, or tells that there is none. */
    internal fun check(): Boolean = running?.check() != null

    private fun checkIntent(context: Context) = PendingIntent.getBroadcast(
      context, 0, Intent(context, PushSocketReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
  }
}

/** The phone restarted, the app was updated, or it is time to check: Application.onCreate has set up [CocoPush] by now. */
class PushSocketReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (!PushSocketService.check()) CocoPush.start(context.applicationContext)
  }
}

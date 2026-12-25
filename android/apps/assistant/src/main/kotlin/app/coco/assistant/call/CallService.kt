package app.coco.assistant.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.coco.assistant.AssistantApp
import app.coco.assistant.R
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps a conversation going, and its microphone, while the card isn't on the screen. It ends with the conversation, or when the screen goes dark. */
class CallService : Service() {
  private val scope = MainScope()
  private val call get() = (application as AssistantApp).call
  private val dark = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = call.stop()
  }

  override fun onCreate() {
    super.onCreate()
    ContextCompat.registerReceiver(this, dark, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == END) {
      call.stop()
      return START_NOT_STICKY
    }
    try {
      ServiceCompat.startForeground(this, 1, notification(), if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
      running = true
    } catch (e: Exception) {
      Log.w("Coco", "The conversation can't go on without the card", e)
      stopSelf()
      return START_NOT_STICKY
    }
    scope.launch {
      call.running.first { !it }
      running = false
      stopSelf()
    }
    return START_NOT_STICKY
  }

  private fun notification(): Notification {
    getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Conversation", NotificationManager.IMPORTANCE_LOW))
    val end = PendingIntent.getService(this, 0, Intent(this, CallService::class.java).setAction(END), PendingIntent.FLAG_IMMUTABLE)
    return Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle("Coco is listening")
      .addAction(Notification.Action.Builder(null, "End", end).build())
      .setOngoing(true)
      .build()
  }

  override fun onDestroy() {
    running = false
    unregisterReceiver(dark)
    scope.cancel()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val CHANNEL = "conversation"
    private const val END = "end"

    /** Whether the conversation can do without the card. */
    var running = false
      private set

    /** Only while the card is on the screen. (`startForegroundService`, for later, would end the whole app if the phone is slow.) */
    fun start(context: Context) = try {
      context.startService(Intent(context, CallService::class.java)).let {}
    } catch (e: IllegalStateException) {
      Log.w("Coco", "Android doesn't let the conversation go on without the card", e).let {}
    }
  }
}

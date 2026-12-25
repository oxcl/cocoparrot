package app.coco.core.alarm

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.coco.core.common.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The noise of a loud alarm, made by the app itself: the phone's alarm sound at the alarm volume, over and over, and
 * vibration. Not left to the notification, because phones (Xiaomi's above all) mute the notifications of an app as they
 * see fit. [AlarmRingService] keeps the process alive meanwhile.
 */
internal object AlarmSound {
  private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private var player: MediaPlayer? = null
  private var tone: ToneGenerator? = null
  private var end: Job? = null
  private var service: Service? = null

  @Volatile var ringing = false
    private set

  /** Sounds for [forMs] from now, however often it is called; null is silence. */
  @Synchronized fun set(context: Context, forMs: Long?) {
    end?.cancel()
    if (forMs == null || forMs <= 0) return stop(context)
    end = scope.launch {
      delay(forMs)
      set(context, null)
    }
    if (ringing) return
    ringing = true
    // Each stands alone: a phone that refuses one of them still gets the others.
    attempt(context) { ContextCompat.startForegroundService(context, Intent(context, AlarmRingService::class.java)) }
    attempt(context) { vibrate(context) }
    attempt(context) { play(context) }
  }

  private fun stop(context: Context) {
    if (!ringing) return
    ringing = false
    attempt(context) { player?.release() }
    attempt(context) { tone?.release() }
    attempt(context) { context.getSystemService(Vibrator::class.java).cancel() }
    player = null
    tone = null
    // One that is only just starting looks at [ringing] itself: a service stopped before it is in the foreground crashes the app.
    service?.stopSelf()
  }

  private fun play(context: Context) {
    val sounds = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
      .flatMap { listOf(RingtoneManager.getActualDefaultRingtoneUri(context, it), RingtoneManager.getDefaultUri(it)) }
    // The chosen sound can be "none", or a file this app may not read.
    player = sounds.filterNotNull().distinct().firstNotNullOfOrNull { start(context, it) }
    if (player == null) tone = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME).apply { startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD) }
  }

  private fun start(context: Context, sound: Uri): MediaPlayer? {
    val p = MediaPlayer()
    return try {
      p.setAudioAttributes(attributes)
      p.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
      p.setDataSource(context, sound)
      p.isLooping = true
      p.prepare()
      p.start()
      p
    } catch (_: Exception) {
      p.release()
      null
    }
  }

  private fun vibrate(context: Context) {
    val effect = VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0)
    val vibrator = context.getSystemService(Vibrator::class.java)
    // The usage lets it go on while the app is not on the screen.
    if (Build.VERSION.SDK_INT >= 33) vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)) else @Suppress("DEPRECATION") vibrator.vibrate(effect, attributes)
  }

  @Synchronized fun attach(s: Service) {
    service = s
    if (!ringing) s.stopSelf()
  }

  @Synchronized fun detach(s: Service) {
    if (service === s) service = null
  }

  private inline fun attempt(context: Context, block: () -> Unit) {
    try {
      block()
    } catch (e: Exception) {
      CrashReporter.record(context, e)
    }
  }
}

/** Runs while [AlarmSound] sounds. Its quiet notification opens the alarm's screen. */
class AlarmRingService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // The type made for alarms needs the exact-alarm permission.
    val type = if (Build.VERSION.SDK_INT >= 34 && AlarmPermissions.canSetExact(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
    try {
      ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
    } catch (e: Exception) {
      CrashReporter.record(this, e)
      stopSelf()
      return START_NOT_STICKY
    }
    AlarmSound.attach(this)
    return START_NOT_STICKY
  }

  override fun onDestroy() = AlarmSound.detach(this)

  private fun notification(): Notification =
    NotificationCompat.Builder(this, CocoAlarms.CHANNEL_RINGING)
      .setSmallIcon(CocoAlarms.smallIcon(this, CocoAlarms.ringing.value.firstOrNull()?.content?.rungFor))
      .setContentTitle("Alarm is ringing")
      .setContentIntent(PendingIntent.getActivity(this, 0, CocoAlarms.screen(this), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
      .setOngoing(true)
      .setSilent(true)
      .build()

  private companion object {
    const val NOTIFICATION_ID = 0x414C
  }
}

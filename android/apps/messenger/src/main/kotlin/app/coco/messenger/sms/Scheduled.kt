package app.coco.messenger.sms

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.ScheduledText
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.ui.ForSmsApp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Texts that go out later. This phone keeps them and sends them, also through the line of another phone. */
object Scheduled {
  private const val TAG = "Scheduled"
  private val lock = Mutex()

  suspend fun add(context: Context, lineId: Int, address: String, body: String, pictures: List<Uri>, at: Long) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    // Android lets us read what was picked only for a while.
    val kept = pictures.map { uri ->
      File(folder(app), UUID.randomUUID().toString()).apply { app.contentResolver.openInputStream(uri)!!.use { from -> outputStream().use(from::copyTo) } }
    }
    val own = Cloud.isOwn(app, lineId)
    PhoneState.get(app).schedule(if (own) PHONE else lineId, SimLines.subIdFor(app, lineId) ?: -1, address, body, kept.map { it.name }, at)
    setAlarm(app)
  }

  suspend fun change(context: Context, s: ScheduledText, body: String = s.body, at: Long = s.at) = withContext(Dispatchers.IO) {
    PhoneState.get(context).reschedule(s.id, body, at)
    sendDue(context)
  }

  suspend fun remove(context: Context, s: ScheduledText) = withContext(Dispatchers.IO) {
    PhoneState.get(context).unschedule(s.id)
    s.pictures.forEach { File(folder(context), it).delete() }
    setAlarm(context)
  }

  fun pictures(context: Context, s: ScheduledText): List<Uri> = s.pictures.map { Uri.fromFile(File(folder(context), it)) }

  /** The line it goes through, as the app counts them now. */
  fun lineOf(context: Context, s: ScheduledText): Int =
    if (s.line != PHONE) s.line else if (Cloud.registered.value) SimLines.lineFor(context, s.subId) ?: PHONE else PHONE

  private fun folder(context: Context) = File(context.filesDir, "scheduled").apply { mkdirs() }

  /** Sends what is due, and has the phone wake the app for the next one. */
  suspend fun sendDue(context: Context) = lock.withLock {
    withContext(Dispatchers.IO) {
      val phone = PhoneState.get(context)
      for (s in phone.takeDue(System.currentTimeMillis())) {
        try {
          check(ForSmsApp.granted(context) || s.line != PHONE) { "Coco isn't this phone's SMS app any more." }
          Cloud.send(context, lineOf(context, s), s.address, s.body, pictures(context, s), later = true)
          remove(context, s)
        } catch (e: Exception) {
          Log.w(TAG, "Couldn't send a scheduled text", e)
          MessengerItems.notSent(context, SmsMessage(0, 0, s.address, s.body, System.currentTimeMillis(), 5, true, s.subId), "${e.message ?: "Something went wrong."} It waits under Scheduled.")
        }
      }
      setAlarm(context)
    }
  }

  /** Without it Android sends them when it wakes up anyway, some minutes late. */
  fun canBeExact(context: Context) = Build.VERSION.SDK_INT < 31 || alarms(context).canScheduleExactAlarms()

  fun askToBeExact(context: Context) {
    if (Build.VERSION.SDK_INT >= 31) context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
  }

  private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

  private fun setAlarm(context: Context) {
    val alarm = PendingIntent.getBroadcast(context, 0, Intent(context, ScheduledReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val next = PhoneState.get(context).scheduled.value.firstOrNull { !it.failed }?.at ?: return alarms(context).cancel(alarm)
    if (canBeExact(context)) alarms(context).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
    else alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
  }
}

/** The time of a scheduled text, and what makes Android forget or move an alarm: a restart, an update, another clock. */
class ScheduledReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext as CocoApp
    val pending = goAsync()
    app.scope.launch {
      try {
        Scheduled.sendDue(app)
      } finally {
        pending.finish()
      }
    }
  }
}

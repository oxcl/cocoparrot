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
import app.coco.messenger.cloud.StateRequest
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.ScheduledText
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.ui.ForSmsApp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Texts that go out later. This phone keeps them and sends them, also through the line of another phone. */
object Scheduled {
  private const val TAG = "Scheduled"
  private const val DAY_MS = 24 * 3600_000L
  private val lock = Mutex()

  /** The longest a text waits only so that it can be taken back ([PrefsStore.UNDO_SECONDS]). */
  private const val SOON_MS = 11_000L

  /** Whether [s] is about to go out by itself, after Send was pressed. */
  fun isSoon(s: ScheduledText, now: Long = System.currentTimeMillis()) = !s.failed && s.at - now < SOON_MS

  /** [subId]: the SIM card, where [lineId] doesn't say it. */
  suspend fun add(context: Context, lineId: Int, address: String, body: String, pictures: List<Uri>, at: Long, subId: Int? = null) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    // Android lets us read what was picked only for a while.
    val kept = pictures.map { uri ->
      File(folder(app), UUID.randomUUID().toString()).apply { app.contentResolver.openInputStream(uri)!!.use { from -> outputStream().use(from::copyTo) } }
    }
    val own = Cloud.isOwn(app, lineId)
    PhoneState.get(app).schedule(if (own) PHONE else lineId, SimLines.subIdFor(app, lineId)?.takeIf { it >= 0 } ?: subId ?: -1, address, body, kept.map { it.name }, at)
    setAlarm(app)
    // Sooner than an alarm is sure to come.
    val wait = at - System.currentTimeMillis()
    if (wait < SOON_MS) (app as CocoApp).scope.launch {
      delay(wait)
      sendDue(app)
    }
  }

  /** Send was pressed: at once, or after the seconds the person wants to take it back in. */
  suspend fun sendNow(context: Context, lineId: Int, address: String, body: String, pictures: List<Uri>, sim: Int? = null) {
    val wait = PrefsStore.current.value.undoSeconds
    if (wait == 0) return Cloud.send(context, lineId, address, body, pictures, sim = sim)
    add(context, lineId, address, body, pictures, System.currentTimeMillis() + wait * 1000L, sim)
    Cloud.setState(context, lineId, addressKey(address), StateRequest(read = true))
    Cloud.saveDraft(context, lineId, address, "")
  }

  /** Takes a text back before it goes out: its pictures, to be sent with it after all; null when it is on its way already. */
  suspend fun takeBack(context: Context, s: ScheduledText): List<Uri>? = withContext(Dispatchers.IO) {
    if (!PhoneState.get(context).takeBack(s.id)) return@withContext null
    setAlarm(context)
    pictures(context, s)
  }

  /** The pictures of texts that were taken back and not sent for a day. */
  private fun clearPictures(context: Context, waiting: List<ScheduledText>) {
    val used = waiting.flatMap { it.pictures }.toSet()
    folder(context).listFiles()?.filter { it.name !in used && System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.delete() }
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

  /** Sends what is due, reminds of what was to be, and has the phone wake the app for the next one. */
  suspend fun sendDue(context: Context) = lock.withLock {
    withContext(Dispatchers.IO) {
      val phone = PhoneState.get(context)
      for (s in phone.takeDue(System.currentTimeMillis())) {
        try {
          check(ForSmsApp.granted(context) || s.line != PHONE) { "Coco isn't this phone's SMS app any more." }
          Cloud.send(context, lineOf(context, s), s.address, s.body, pictures(context, s), later = true, sim = s.subId.takeIf { it >= 0 })
          remove(context, s)
        } catch (e: Exception) {
          Log.w(TAG, "Couldn't send a scheduled text", e)
          MessengerItems.notSent(context, SmsMessage(0, 0, s.address, s.body, System.currentTimeMillis(), 5, true, s.subId), "${e.message ?: "Something went wrong."} It waits under Scheduled.")
        }
      }
      Reminders.showDue(context)
      clearPictures(context, phone.scheduled.value)
      setAlarm(context)
    }
  }

  /** Without it Android sends them when it wakes up anyway, some minutes late. */
  fun canBeExact(context: Context) = Build.VERSION.SDK_INT < 31 || alarms(context).canScheduleExactAlarms()

  fun askToBeExact(context: Context) {
    if (Build.VERSION.SDK_INT >= 31) context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
  }

  private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

  internal fun setAlarm(context: Context) {
    val alarm = PendingIntent.getBroadcast(context, 0, Intent(context, ScheduledReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val phone = PhoneState.get(context)
    val next = listOfNotNull(phone.scheduled.value.firstOrNull { !it.failed }?.at, phone.reminders.value.firstOrNull()?.at).minOrNull() ?: return alarms(context).cancel(alarm)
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

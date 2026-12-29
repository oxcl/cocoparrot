package app.coco.messenger.sms

import android.content.Context
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.Reminder
import app.coco.messenger.notify.MessengerItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Messages the person wants to be told of again: a notification at the time they chose. They share the alarm of [Scheduled]. */
object Reminders {
  suspend fun add(context: Context, r: Reminder) = withContext(Dispatchers.IO) {
    PhoneState.get(context).remind(r)
    Scheduled.setAlarm(context)
  }

  suspend fun remove(context: Context, r: Reminder) = withContext(Dispatchers.IO) {
    PhoneState.get(context).forgetReminder(r.key, r.date)
    Scheduled.setAlarm(context)
  }

  fun showDue(context: Context, now: Long = System.currentTimeMillis()) {
    val phone = PhoneState.get(context)
    for (r in phone.reminders.value.filter { it.at <= now }) {
      MessengerItems.remind(context, r.copy(line = if (r.line == PHONE && Cloud.registered.value) SimLines.lineFor(context, null) ?: PHONE else r.line))
      phone.forgetReminder(r.key, r.date)
    }
  }
}

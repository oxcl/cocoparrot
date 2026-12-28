package app.coco.core.handover

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import app.coco.core.common.CrashReporter

/**
 * An app with reminders lets Coco Hub post them in its name: the phone then shows this app's icon and name, not the Hub's
 * (docs/SHARED.md §11). The Hub posts on channels of the app, which only the app can make.
 */
object HubMayPost {
  const val CHANNEL_ALARM = "hub_loud"
  const val CHANNEL_REMINDER = "hub_reminder"

  /** From this Android on the Hub can see whether the person allows the app's notifications; before, it posts as itself. */
  const val SINCE = 33

  internal fun allow(context: Context, hub: String) {
    if (Build.VERSION.SDK_INT < SINCE) return
    try {
      val nm = context.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(
        NotificationChannel(CHANNEL_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "Rings like a clock alarm until you answer"
          // The Hub makes the noise (AlarmSound).
          setSound(null, null)
          enableVibration(false)
          lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        },
      )
      nm.createNotificationChannel(
        NotificationChannel(CHANNEL_REMINDER, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "A notification when something is due"
          lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        },
      )
      // Each time: the phone forgets it when the Hub is installed anew.
      nm.setNotificationDelegate(hub)
    } catch (e: Exception) {
      CrashReporter.record(context, e) // the Hub posts as itself, and the reminders are handed over all the same
    }
  }
}

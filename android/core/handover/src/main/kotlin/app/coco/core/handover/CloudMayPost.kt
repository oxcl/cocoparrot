package app.coco.core.handover

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import app.coco.core.common.CrashReporter

/**
 * An app with reminders lets Coco Cloud post them in its name: the phone then shows this app's icon and name, not Coco Cloud's
 * (docs/SHARED.md §11). Coco Cloud posts on channels of the app, which only the app can make.
 */
object CloudMayPost {
  const val CHANNEL_ALARM = "cloud_loud"
  const val CHANNEL_REMINDER = "cloud_reminder"

  /** From this Android on Coco Cloud can see whether the person allows the app's notifications; before, it posts as itself. */
  const val SINCE = 33

  internal fun allow(context: Context, cloudApp: String) {
    if (Build.VERSION.SDK_INT < SINCE) return
    try {
      val nm = context.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(
        NotificationChannel(CHANNEL_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "Rings like a clock alarm until you answer"
          // Coco Cloud makes the noise (AlarmSound).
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
      // Each time: the phone forgets it when Coco Cloud is installed anew.
      nm.setNotificationDelegate(cloudApp)
    } catch (e: Exception) {
      CrashReporter.record(context, e) // Coco Cloud posts as itself, and the reminders are handed over all the same
    }
  }
}

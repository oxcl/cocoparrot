package app.coco.core.handover

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/**
 * Says that nothing rings because Coco Cloud isn't on this phone, also to somebody who doesn't open the app: once a day while there
 * is something to be reminded of. [CloudBanner] in the app says the same and has the button.
 */
internal object CloudMissing {
  private const val CHANNEL = "cloud_missing"
  private const val ID = 0x4855
  private const val KEY = "toldAt"
  private const val DAY = 86_400_000L

  private fun kv(context: Context) = SharedPreferencesStore(context, "cloud_missing")

  @SuppressLint("MissingPermission") // checked: areNotificationsEnabled
  fun tell(context: Context, now: Long) {
    val manager = NotificationManagerCompat.from(context)
    val last = kv(context).getString(KEY)?.toLongOrNull()
    if (!manager.areNotificationsEnabled() || last != null && now - last in 0 until DAY) return
    manager.createNotificationChannel(
      NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Reminders that can't ring").build(),
    )
    val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
    manager.notify(
      ID,
      NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(icon(context))
        .setContentTitle("Reminders won't ring")
        .setContentText("Install or update Coco Cloud: it rings them.")
        .setContentIntent(open?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) })
        .setAutoCancel(true)
        .build(),
    )
    kv(context).putString(KEY, now.toString())
  }

  /** Coco Cloud is there. */
  fun over(context: Context) {
    if (kv(context).getString(KEY) == null) return
    NotificationManagerCompat.from(context).cancel(ID)
    kv(context).remove(KEY)
  }

  /** The app's status bar icon (docs/SHARED.md §11). */
  private fun icon(context: Context) =
    context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData?.getInt("app.coco.notification_icon")?.takeIf { it != 0 }
      ?: android.R.drawable.ic_dialog_alert
}

/** After an update of the app: Coco Cloud hears from it before anybody opens it, or the person hears that there is none. */
class AppUpdatedReceiver : BroadcastReceiver() {
  @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
    val pending = goAsync()
    GlobalScope.launch(Dispatchers.IO) { try { CloudReminders.publish() } finally { pending?.finish() } }
  }
}

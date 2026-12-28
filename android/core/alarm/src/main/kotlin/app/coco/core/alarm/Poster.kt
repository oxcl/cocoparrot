package app.coco.core.alarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.coco.core.common.CrashReporter
import app.coco.core.handover.CloudMayPost
import app.coco.core.push.CocoNotifier

/**
 * Posts a reminder in the name of the app it is for, where that app and the phone allow it ([CloudMayPost]), else as this app: a
 * reminder that isn't shown is worse than one with the wrong icon. Not for the main thread.
 */
object Poster {
  private const val WAIT_NS = 1_000_000_000L

  /** [channel] is [CocoAlarms.CHANNEL_ALARM] or [CocoAlarms.CHANNEL_REMINDER]. [fill] sets everything else but the icons and the name. */
  @SuppressLint("MissingPermission") // checked by canPost
  fun post(context: Context, rungFor: RungFor?, channel: String, tag: String, id: Int, fill: NotificationCompat.Builder.() -> Unit) {
    val other = rungFor?.packageName
    if (other != null && Build.VERSION.SDK_INT >= CloudMayPost.SINCE) {
      val theirs = if (channel == CocoAlarms.CHANNEL_ALARM) CloudMayPost.CHANNEL_ALARM else CloudMayPost.CHANNEL_REMINDER
      if (mayPostAs(context, other, theirs, loud = channel == CocoAlarms.CHANNEL_ALARM)) {
        val n = NotificationCompat.Builder(context, theirs).setSmallIcon(CocoAlarms.smallIcon(context, rungFor)).apply(fill).build()
        if (postAs(context, other, tag, id) { it.notifyAsPackage(other, tag, id, n) }) return cancel(context, tag, id, except = other)
      }
    }
    cancel(context, tag, id, except = context.packageName)
    if (!CocoNotifier.canPost(context)) return
    // On the phones that show this app's icon, the other's is at least in the notification.
    val n = NotificationCompat.Builder(context, channel).setSmallIcon(CocoAlarms.smallIcon(context, rungFor)).setLargeIcon(rungFor?.icon).setSubText(rungFor?.name).apply(fill).build()
    NotificationManagerCompat.from(context).notify(tag, id, n)
  }

  /** Takes it away, in whoever's name it was posted; [except] for that app's. */
  fun cancel(context: Context, tag: String, id: Int, except: String? = null) {
    if (except != context.packageName) NotificationManagerCompat.from(context).cancel(tag, id)
    if (Build.VERSION.SDK_INT < CloudMayPost.SINCE) return
    val nm = context.getSystemService(NotificationManager::class.java)
    for (n in nm.activeNotifications) if (n.tag == tag && n.id == id && n.packageName != context.packageName && n.packageName != except) nm.cancelAsPackage(n.packageName, tag, id)
  }

  /** The phone drops without a word what the person has turned off for that app. */
  @RequiresApi(CloudMayPost.SINCE)
  private fun mayPostAs(context: Context, app: String, channel: String, loud: Boolean): Boolean = try {
    fun has(permission: String) = context.packageManager.checkPermission(permission, app) == PackageManager.PERMISSION_GRANTED
    context.getSystemService(NotificationManager::class.java).canNotifyAsPackage(app) &&
      has(Manifest.permission.POST_NOTIFICATIONS) &&
      (!loud || has(Manifest.permission.USE_FULL_SCREEN_INTENT)) &&
      // Asked as that app: a delegate may look.
      context.createPackageContext(app, 0).getSystemService(NotificationManager::class.java).getNotificationChannel(channel).let { it != null && it.importance != NotificationManager.IMPORTANCE_NONE }
  } catch (_: Exception) {
    false // it was taken off the phone just now, say
  }

  /** Whether it is really there afterwards. The phone takes a moment to post. */
  @RequiresApi(CloudMayPost.SINCE)
  private fun postAs(context: Context, app: String, tag: String, id: Int, post: (NotificationManager) -> Unit): Boolean = try {
    val nm = context.getSystemService(NotificationManager::class.java)
    post(nm)
    val end = System.nanoTime() + WAIT_NS
    fun there() = nm.activeNotifications.any { it.packageName == app && it.tag == tag && it.id == id }
    while (!there() && System.nanoTime() < end) Thread.sleep(20)
    // Too late is too late: it would be there twice.
    there().also { if (!it) nm.cancelAsPackage(app, tag, id) }
  } catch (e: Exception) {
    CrashReporter.record(context, e)
    false
  }
}

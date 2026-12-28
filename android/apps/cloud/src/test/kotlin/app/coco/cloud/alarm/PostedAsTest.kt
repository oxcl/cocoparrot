package app.coco.cloud.alarm

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.Poster
import app.coco.core.alarm.RungFor
import app.coco.core.handover.CloudMayPost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager

/** In whose name a reminder is posted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [PostedAsTest.Phone::class])
class PostedAsTest {
  /** What Android does for an app that another lets post in its name. */
  @Implements(NotificationManager::class)
  class Phone : ShadowNotificationManager() {
    @Implementation override fun canNotifyAsPackage(app: String) = allows

    @Implementation override fun getNotificationChannel(id: String) = theirs[id] ?: super.getNotificationChannel(id) as NotificationChannel?

    @Implementation fun notifyAsPackage(app: String, tag: String, id: Int, n: Notification) {
      if (!drops) posted[app to tag] = StatusBarNotification(app, "cloud", id, tag, 1, 0, 0, n, Process.myUserHandle(), 0)
    }

    @Implementation fun cancelAsPackage(app: String, tag: String, id: Int) {
      posted.remove(app to tag)
    }

    @Implementation override fun getActiveNotifications() = super.getActiveNotifications() + posted.values
  }

  companion object {
    var allows = true
    var drops = false
    val theirs = HashMap<String, NotificationChannel>()
    val posted = LinkedHashMap<Pair<String, String>, StatusBarNotification>()
  }

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val nm = context.getSystemService(NotificationManager::class.java)
  private val calendar = "com.cocoparrot.calendar"

  private fun calendarAllows(vararg permissions: String) {
    val info = PackageInfo().apply {
      packageName = calendar
      applicationInfo = ApplicationInfo().apply { packageName = calendar; nonLocalizedLabel = "Coco Calendar" }
      requestedPermissions = arrayOf(*permissions)
      requestedPermissionsFlags = IntArray(permissions.size) { PackageInfo.REQUESTED_PERMISSION_GRANTED }
    }
    shadowOf(context.packageManager).installPackage(info)
    assertEquals(permissions.isNotEmpty(), context.packageManager.checkPermission(Manifest.permission.POST_NOTIFICATIONS, calendar) == PackageManager.PERMISSION_GRANTED)
  }

  @Before fun install() {
    allows = true
    drops = false
    posted.clear()
    theirs.clear()
    for (id in listOf(CloudMayPost.CHANNEL_ALARM, CloudMayPost.CHANNEL_REMINDER)) theirs[id] = NotificationChannel(id, id, NotificationManager.IMPORTANCE_HIGH)
    calendarAllows(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.USE_FULL_SCREEN_INTENT)
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    CocoAlarms.install(context, cloudAlarms(context, AppReminders(context), CoroutineScope(Dispatchers.Unconfined)))
  }

  private fun post(channel: String = CocoAlarms.CHANNEL_REMINDER) = Poster.post(context, RungFor.of(context, calendar), channel, "t", 1) { setContentTitle("Meeting") }
  private fun shown() = nm.activeNotifications.map { it.packageName to it.notification.channelId }

  @Test fun itIsTheAppsOwn_andGoesAwayAgain() {
    post()
    assertEquals(listOf(calendar to CloudMayPost.CHANNEL_REMINDER), shown())
    assertEquals(null, nm.activeNotifications.single().notification.extras.getString(Notification.EXTRA_SUB_TEXT))
    Poster.cancel(context, "t", 1)
    assertEquals(emptyList<Any>(), shown())
    post(CocoAlarms.CHANNEL_ALARM)
    assertEquals(listOf(calendar to CloudMayPost.CHANNEL_ALARM), shown())
  }

  private val itself = listOf(context.packageName to CocoAlarms.CHANNEL_REMINDER)

  @Test fun withoutTheAppsLeave_cocoCloudPostsItItself() {
    allows = false
    post()
    assertEquals(itself, shown())
    // The app was updated since: it isn't there twice.
    allows = true
    post()
    assertEquals(listOf(calendar), shown().map { it.first })
    allows = false
    post()
    assertEquals(itself, shown())
  }

  @Test fun whatThePhoneWouldDrop_cocoCloudPostsItself() {
    calendarAllows()
    post()
    assertEquals(itself, shown())
    install()
    theirs[CloudMayPost.CHANNEL_REMINDER] = NotificationChannel("x", "x", NotificationManager.IMPORTANCE_NONE)
    post()
    assertEquals(itself, shown())
    install()
    drops = true
    post()
    assertEquals(itself, shown())
    assertEquals("Coco Calendar", nm.activeNotifications.single().notification.extras.getString(Notification.EXTRA_SUB_TEXT))
  }
}

package app.coco.core.handover

import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudMayPostTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val nm = context.getSystemService(NotificationManager::class.java)

  @Test fun cocoCloudMayPost_onChannelsOfTheApp() {
    CloudMayPost.allow(context, "com.cocoparrot.cloud")
    assertEquals("com.cocoparrot.cloud", nm.notificationDelegate)
    // Coco Cloud makes the noise of a loud alarm itself.
    assertNull(nm.getNotificationChannel(CloudMayPost.CHANNEL_ALARM).sound)
    assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel(CloudMayPost.CHANNEL_REMINDER).importance)
  }

  /** There Coco Cloud posts as itself: channels nobody uses would only confuse. */
  @Config(sdk = [32]) @Test fun beforeAndroid13_nothing() {
    CloudMayPost.allow(context, "com.cocoparrot.cloud")
    assertNull(nm.notificationDelegate)
    assertTrue(nm.notificationChannels.isEmpty())
  }
}

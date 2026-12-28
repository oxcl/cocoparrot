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
class HubMayPostTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val nm = context.getSystemService(NotificationManager::class.java)

  @Test fun theHubMayPost_onChannelsOfTheApp() {
    HubMayPost.allow(context, "com.cocoparrot.coco")
    assertEquals("com.cocoparrot.coco", nm.notificationDelegate)
    // The Hub makes the noise of a loud alarm itself.
    assertNull(nm.getNotificationChannel(HubMayPost.CHANNEL_ALARM).sound)
    assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel(HubMayPost.CHANNEL_REMINDER).importance)
  }

  /** There the Hub posts as itself: channels nobody uses would only confuse. */
  @Config(sdk = [32]) @Test fun beforeAndroid13_nothing() {
    HubMayPost.allow(context, "com.cocoparrot.coco")
    assertNull(nm.notificationDelegate)
    assertTrue(nm.notificationChannels.isEmpty())
  }
}

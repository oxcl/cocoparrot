package app.coco.push

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.net.toUri
import androidx.work.Configuration
import app.coco.core.cloud.CloudReturnActivity
import app.coco.core.push.CocoPush
import app.coco.core.push.UnifiedPush
import app.coco.push.data.ReceivedApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Robolectric starts the app before Android's own start of WorkManager. */
class TestPushApp : PushApp(), Configuration.Provider {
  override val workManagerConfiguration get() = Configuration.Builder().build()
}

/** The real app on a simulated phone, where nobody is signed in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestPushApp::class)
class PhoneTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()
  private val app get() = PushApp.of(compose.activity)

  @Before fun pastTheFirstStart() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    compose.onNodeWithText("Next").performClick()
    compose.onNodeWithText("Get started").performClick()
  }

  @Test fun itSaysWhatItNeeds_andOpensTheSetUp() {
    compose.onNodeWithText("It needs a server of yours").assertIsDisplayed()
    compose.onNodeWithText("Set up").performClick()
    compose.onNodeWithText("Sign in with Cloudflare").performScrollTo().assertIsDisplayed()
  }

  @Test fun thePageAfterSigningInAtCloudflare_opensThisApp() {
    val link = Intent(Intent.ACTION_VIEW, "${app.packageName}://cloudflare?code=c".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    assertEquals(CloudReturnActivity::class.java.name, app.packageManager.resolveActivity(link, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
  }

  @Test fun anAppThatAsks_isToldToWait_andListed() {
    val who = PendingIntent.getBroadcast(app, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
    app.sendBroadcast(Intent(UnifiedPush.REGISTER).setPackage(app.packageName).putExtra(UnifiedPush.TOKEN, "t1").putExtra("pi", who))
    compose.waitUntil(5_000) { app.apps.apps.value.isNotEmpty() }
    compose.waitUntil(5_000) { shadowOf(app).broadcastIntents.any { it.action == UnifiedPush.REGISTRATION_FAILED } }
    val answer = shadowOf(app).broadcastIntents.first { it.action == UnifiedPush.REGISTRATION_FAILED }
    assertEquals(listOf(app.packageName, "t1", UnifiedPush.ACTION_REQUIRED), listOf(answer.`package`, answer.getStringExtra(UnifiedPush.TOKEN), answer.getStringExtra(UnifiedPush.REASON)))
    compose.onNodeWithText("Waiting until Coco Push is set up and online.").performScrollTo().assertIsDisplayed()
  }

  @Test fun anAppThatDoesntSayWhoItIs_isIgnored() {
    app.sendBroadcast(Intent(UnifiedPush.REGISTER).setPackage(app.packageName).putExtra(UnifiedPush.TOKEN, "t9"))
    compose.waitForIdle()
    assertTrue(app.apps.apps.value.none { it.token == "t9" })
  }

  @Test fun aMessage_goesToTheAppItIsFor() {
    AndroidAppMessenger(app).message(ReceivedApp("t1", app.packageName, "a1"), byteArrayOf(1, 2, 3))
    val sent = shadowOf(app).broadcastIntents.last { it.action == UnifiedPush.MESSAGE }
    assertEquals(app.packageName, sent.`package`)
    assertArrayEquals(byteArrayOf(1, 2, 3), sent.getByteArrayExtra(UnifiedPush.BYTES))
    assertFalse(CocoPush.dispatch(app, mapOf("kind" to "web", "to" to "nobody", "body" to "AQID")).let { runBlocking { app.apps.message("nobody", ByteArray(0)) } })
  }
}

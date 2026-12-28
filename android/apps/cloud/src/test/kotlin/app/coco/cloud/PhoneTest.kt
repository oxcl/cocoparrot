package app.coco.cloud

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.net.toUri
import androidx.work.Configuration
import app.coco.cloud.alarm.RingProvider
import app.coco.cloud.cloudflare.CloudReturnActivity
import app.coco.cloud.cloudflare.ShadowSigners
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.NotLetInException
import app.coco.core.handover.AppLink
import app.coco.core.push.CocoPush
import app.coco.core.push.UnifiedPush
import app.coco.cloud.data.ReceivedApp
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo

/** Robolectric starts the app before Android's own start of WorkManager. */
class TestCloudApp : CloudApp(), Configuration.Provider {
  override val workManagerConfiguration get() = Configuration.Builder().build()
}

/** The real app on a simulated phone, where nobody is signed in. */
@OptIn(DelicateCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestCloudApp::class, shadows = [ShadowSigners::class])
class PhoneTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()
  private val app get() = CloudApp.of(compose.activity)

  @Before fun pastTheFirstStart() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    repeat(2) { compose.onNodeWithText("Next").performClick() }
    compose.onNodeWithText("Get started").performClick()
    // The simulated phone doesn't allow alarms; they can wait.
    compose.onNodeWithText("Continue").performClick()
  }

  @Test fun itOffersTheOneSignIn_andAnAppThatAsksComesFirst() {
    compose.onNodeWithText("Sign in with Cloudflare").performScrollTo().assertIsDisplayed()
    compose.runOnUiThread { app.cloudflare.ask(app.packageName) }
    compose.onNodeWithText("A server for Coco Cloud").assertIsDisplayed()
    compose.onNodeWithText("Not now").performScrollTo().performClick()
    compose.onNodeWithText("A server for Coco Cloud").assertDoesNotExist()
  }

  /** The way every other app's reminders go: found by its action. Robolectric doesn't say who asks, so nothing is taken. */
  @Test fun theOneThatRingsIsFound_andWhatWouldKeepItFromRingingIsSaidFirst() {
    val ring = app.packageManager.resolveContentProvider("${app.packageName}.ring", 0)
    assertEquals(RingProvider::class.java.name, ring?.name)
    assertEquals(ring?.authority, app.packageManager.queryIntentContentProviders(Intent(AppLink.CLOUD), 0).single().providerInfo.authority)
    assertNull(app.contentResolver.call("content://${app.packageName}.ring".toUri(), AppLink.EXCHANGE, null, null))
    compose.onNodeWithText("Alarms may not ring").assertIsDisplayed()
    compose.onNodeWithText("Try a loud alarm").performScrollTo().performClick()
    compose.waitUntil(5_000) { shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isNotEmpty() }
  }

  /** The way every other app goes: found by its action, asked through Android. Robolectric doesn't say who asks, and then nobody gets in. */
  @Test fun cocoIsFound_andWhoCantBeNamedGetsNothing() {
    val own = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    val cloudApp = CocoCloud(app)
    assertTrue(cloudApp.isHere())
    val asked = GlobalScope.async(Dispatchers.IO) { cloudApp.ask() }
    compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); asked.isCompleted }
    assertNull(runBlocking { asked.await() })
    assertNull(app.cloudflare.state.value.asking)
    val token = GlobalScope.async(Dispatchers.IO) { runCatching { cloudApp.token() } }
    compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); token.isCompleted }
    assertTrue(runBlocking { token.await() }.exceptionOrNull() is NotLetInException)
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
    compose.onNodeWithText("Notifications wait until Coco Cloud is set up and online.").performScrollTo().assertIsDisplayed()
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

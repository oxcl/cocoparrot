package app.coco.assistant

import android.app.AppOpsManager
import android.app.Application
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.ui.LockScreenNotice
import app.coco.core.common.Xiaomi
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAppOpsManager
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockScreenNoticeTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun lockScreen(mode: Int) = (shadowOf(app.getSystemService(AppOpsManager::class.java)) as ShadowAppOpsManager).setMode(10020, Process.myUid(), app.packageName, mode)

  @Test fun `only a Xiaomi with the switch off asks for it, and opens its page`() {
    lockScreen(AppOpsManager.MODE_IGNORED)
    assertTrue(Xiaomi.allows(app, Xiaomi.Switch.LockScreen)) // another maker
    ShadowBuild.setManufacturer("Xiaomi")
    assertFalse(Xiaomi.allows(app, Xiaomi.Switch.LockScreen))

    rule.setContent { CocoTheme(AssistantBrand) { LockScreenNotice() } }
    rule.onNodeWithText("Coco can't open on the lock screen").assertIsDisplayed()
    rule.onNodeWithText("Open the permission").performClick()
    val opened = shadowOf(app).nextStartedActivity
    assertEquals("miui.intent.action.APP_PERM_EDITOR", opened.action)
    assertEquals(app.packageName, opened.getStringExtra("extra_pkgname"))

    lockScreen(AppOpsManager.MODE_ALLOWED)
    assertTrue(Xiaomi.allows(app, Xiaomi.Switch.LockScreen))
  }
}

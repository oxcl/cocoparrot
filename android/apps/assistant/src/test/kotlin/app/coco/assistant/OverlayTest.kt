package app.coco.assistant

import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.data.Action
import app.coco.assistant.screen.Floating
import app.coco.assistant.screen.ScreenService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/** The bar in a real window of the service, and no longer than it is needed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AssistantApp::class)
class OverlayTest {
  private val app = ApplicationProvider.getApplicationContext<AssistantApp>()
  private val controller = Robolectric.buildService(ScreenService::class.java).create()
  private val service = controller.get()

  private fun views(): List<View> {
    ShadowLooper.idleMainLooper()
    return Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java)).views
  }

  @Test fun `shows the bar while Coco works in another app`() {
    ReflectionHelpers.callInstanceMethod<Any>(service, "onServiceConnected")
    assertNotNull(app.screen.service.value)
    assertEquals(0, views().size) // no conversation: nothing is shown

    app.writing.value = Floating(Floating.Status.Working, null, {}, {})
    val bar = views().single()
    val params = bar.layoutParams as WindowManager.LayoutParams
    assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type)
    service.untouchable(true)
    assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
    service.untouchable(false)
    assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

    app.writing.value = Floating(Floating.Status.Done, "It's sent.", {}, {})
    assertEquals(bar, views().single())
    app.writing.value = null
    assertEquals(0, views().size)

    app.writing.value = Floating(Floating.Status.Working, null, {}, {})
    assertEquals(1, views().size)
    controller.destroy()
    assertEquals(0, views().size)
    assertNull(app.screen.service.value)
  }
}

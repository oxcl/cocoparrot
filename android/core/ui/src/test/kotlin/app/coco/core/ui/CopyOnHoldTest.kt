package app.coco.core.ui

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Touching and holding an address copies it; a tap still does what it did. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CopyOnHoldTest {
  @get:Rule val rule = createComposeRule()

  private var taps = 0
  private val copied get() = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text

  private fun hold(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).performTouchInput { longClick() }.also { rule.waitForIdle() }

  @Test fun holdingCopiesAndTappingDoesNot() {
    rule.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Search, Accents.Green)) {
        val copy = rememberCopy()
        Column {
          DrawerEntry("Account", Icons.Outlined.Search, selected = false, onClick = { taps++ }, copies = "a@coco.test")
          DrawerEntry("Folder", Icons.Outlined.Search, selected = false, onClick = { taps++ })
          CocoCard(onClick = { taps++ }, onLongClick = { copy("b@coco.test") }) { Text("Alias") }
          Text("To: c", Modifier.copyOnHold("c@coco.test"))
        }
      }
    }
    listOf("Account", "Folder", "Alias").forEach { rule.onNodeWithText(it, useUnmergedTree = true).performClick() }
    assertEquals(3, taps)
    assertNull(copied)
    hold("Account"); assertEquals("a@coco.test", copied)
    hold("Alias"); assertEquals("b@coco.test", copied)
    hold("To: c"); assertEquals("c@coco.test", copied)
    assertEquals(3, taps)
  }
}

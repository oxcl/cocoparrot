package app.coco.core.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Going between tabs by swipe and by tap. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class TabbedHomeTest {
  @get:Rule val rule = createComposeRule()

  private var tab by mutableIntStateOf(0)
  private var selecting by mutableStateOf(false)
  private val tapped = mutableListOf<Int>()
  private var composed = 0

  private fun home(swipe: Boolean = true) = rule.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Search, Accents.Green)) {
      TabbedHome(
        listOf("A", "B", "C", "D").map { BottomTab(it, Icons.Outlined.Search) }, tab, { tab = it },
        selectionActions = if (selecting) listOf(SelectionAction("Delete", Icons.Outlined.Search) {}) else null,
        action = TabAction("Write", Icons.Outlined.Edit) { composed++ }, swipe = swipe, onTap = { tapped += it },
      ) { Text("Page $it", Modifier.fillMaxSize()) }
    }
  }

  private fun swipeLeft() = rule.onNodeWithText("Page $tab").performTouchInput { swipeLeft() }.also { rule.waitForIdle() }

  @Test fun aSwipeGoesToTheNextTabPastTheMiddleButton() {
    home()
    swipeLeft()
    assertEquals(1, tab)
    swipeLeft()
    assertEquals(2, tab)
    rule.onNodeWithText("Page 2").performTouchInput { swipeRight() }
    rule.waitForIdle()
    assertEquals(1, tab)
    assertEquals(0, composed)
    assertEquals(emptyList<Int>(), tapped)
  }

  @Test fun aTapShowsTheTabAndSaysSo() {
    home()
    rule.onNodeWithContentDescription("D").performClick()
    rule.onNodeWithText("Page 3").assertExists()
    rule.onNodeWithContentDescription("Write").performClick()
    assertEquals(listOf(3), tapped)
    assertEquals(3, tab)
    assertEquals(1, composed)
  }

  @Test fun noSwipeWhileSelecting() {
    selecting = true
    home()
    swipeLeft()
    assertEquals(0, tab)
  }

  @Test fun noSwipeWhereItIsOff() {
    home(swipe = false)
    swipeLeft()
    assertEquals(0, tab)
  }
}

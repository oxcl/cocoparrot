package app.coco.core.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SwipeLeftTest {
  @get:Rule val rule = createComposeRule()
  private val tabs = PagerState(currentPage = 1) { 3 }
  private var swiped = 0

  private fun show(action: Boolean) = rule.setContent {
    CocoTheme(CocoBrand("App", Icons.Outlined.Archive, Accents.Red)) {
      HorizontalPager(tabs) { page ->
        SwipeLeft(if (action) SwipeAction("Archive", Icons.Outlined.Archive, leaves = false) { swiped++ } else null) { Text("Row $page", Modifier.fillMaxWidth().height(60.dp)) }
      }
    }
  }

  private fun row() = rule.onNodeWithText("Row 1")

  @Test fun toTheLeftItActs_andToTheRightTheTabsMove() {
    show(action = true)
    row().performTouchInput { swipeLeft() }
    rule.waitForIdle()
    assertEquals(1 to 1, swiped to tabs.currentPage)
    row().performTouchInput { swipeRight() }
    rule.waitForIdle()
    assertEquals(1 to 0, swiped to tabs.currentPage)
  }

  @Test fun withNothingToDoTheTabsMoveBothWays() {
    show(action = false)
    row().performTouchInput { swipeLeft() }
    rule.waitForIdle()
    assertEquals(2, tabs.currentPage)
  }
}

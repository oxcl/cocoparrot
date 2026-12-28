package app.coco.core.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PinchForSizeTest {
  @get:Rule val rule = createComposeRule()
  private var size by mutableStateOf(1f)
  private var done = 0
  private val list = LazyListState()

  private fun show() = rule.setContent {
    CocoTheme(CocoBrand("App", Icons.Outlined.Search, Accents.Red)) {
      PinchForSize(size, 0.8f..2f, { size = it }, { done++ }, Modifier.fillMaxSize().testTag("chat")) {
        LazyColumn(Modifier.fillMaxSize(), state = list) { items(100) { Text("Row $it", Modifier.height(40.dp)) } }
      }
    }
  }

  private fun pinch(from: Float, to: Float) {
    rule.onNodeWithTag("chat").performTouchInput {
      pinch(center - Offset(from, 0f), center - Offset(to, 0f), center + Offset(from, 0f), center + Offset(to, 0f))
    }
    rule.waitForIdle()
  }

  @Test fun fingersApartMakeItLarger_andTogetherSmaller_withinBounds() {
    show()
    pinch(50f, 75f)
    assertEquals(1.5f, size, 0.1f)
    assertEquals(1, done)
    pinch(50f, 150f)
    assertEquals(2f, size)
    pinch(150f, 20f)
    assertEquals(0.8f, size)
    assertEquals(0, list.firstVisibleItemIndex)
  }

  @Test fun oneFingerScrollsAsBefore() {
    show()
    rule.onNodeWithTag("chat").performTouchInput { swipeUp() }
    rule.waitForIdle()
    assertEquals(1f to 0, size to done)
    assertTrue(list.firstVisibleItemIndex > 0)
  }
}

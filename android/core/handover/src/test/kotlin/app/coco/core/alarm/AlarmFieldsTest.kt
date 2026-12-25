package app.coco.core.alarm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class AlarmFieldsTest {
  @get:Rule val rule = createComposeRule()

  private var value by mutableStateOf(AlarmRule(AlarmStyle.NOTIFICATION, snoozeMin = 15, nagEveryMin = 20, nagMax = 6))

  private fun show() = rule.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Notifications, Accents.Blue)) { Column(Modifier.verticalScroll(rememberScrollState())) { AlarmStylePicker(value) { value = it }; AlarmNumberFields(value) { value = it } } }
  }

  @Test fun pickingAStyleShowsItsNumbers() {
    show()
    rule.onNodeWithText("Snooze for").assertExists()
    rule.onNodeWithText("Repeat every").assertDoesNotExist()
    rule.onNodeWithText("Notification that nags").performClick()
    assertEquals(AlarmStyle.NAG, value.style)
    rule.onNodeWithText("Repeat every").assertExists()
    rule.onNodeWithContentDescription("More: Repeat every").performScrollTo().performClick()
    rule.onNodeWithContentDescription("Less: Repeat up to").performScrollTo().performClick()
    assertEquals(AlarmRule(AlarmStyle.NAG, 15, 25, 5), value)
  }

  @Test fun onlyNumbersInRangeAreTaken() {
    show()
    fun type(now: String, new: String) = rule.onNode(hasSetTextAction() and hasText(now)).performTextReplacement(new)
    type("15", "30")
    assertEquals(30, value.snoozeMin)
    type("30", "")
    assertEquals(30, value.snoozeMin)
    type("", "9000")
    assertEquals(240, value.snoozeMin)
    rule.onNode(hasSetTextAction() and hasText("240")).assertExists()
    type("240", "0")
    assertEquals(240, value.snoozeMin)
  }
}

package app.coco.assistant

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.screen.Floating
import app.coco.assistant.screen.FloatingBar
import app.coco.assistant.screen.Request
import app.coco.assistant.screen.RequestCard
import app.coco.assistant.screen.Screen
import app.coco.assistant.ui.OtherAppsSection
import app.coco.core.ui.CocoTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What Coco shows over other apps, with large text (1.3×) on a small screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class FloatingTest {
  @get:Rule val rule = createComposeRule()

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun theBarOpensAndStops_andTheQuestionSaysAllOfIt() {
    val pressed = mutableListOf<String>()
    val answer = CompletableDeferred<Boolean>()
    rule.setContent {
      CocoTheme(AssistantBrand) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
          Column(Modifier.background(Color.Gray), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FloatingBar(Floating(Floating.Status.Working, null, { pressed += "open" }, { pressed += "stop" })) { _, _ -> }
            FloatingBar(Floating(Floating.Status.Done, "Sara wrote that she is coming at eight, and asks whether to bring something.", {}, {})) { _, _ -> }
            RequestCard(Request("Send this message to Sara", "Press \"Send\" in Telegram", "I'm on my way, see you at eight!", answer))
          }
        }
      }
    }
    rule.onNodeWithText("Working").assertIsDisplayed().performClick()
    rule.onNodeWithContentDescription("Stop").assertIsDisplayed().performClick()
    assertEquals(listOf("open", "stop"), pressed)
    rule.onNodeWithText("The text there: \"I'm on my way, see you at eight!\"").assertIsDisplayed()
    rule.onNodeWithText("Don't").assertIsDisplayed()
    rule.onNodeWithText("Allow").assertIsDisplayed().performClick()
    assertTrue(answer.getCompleted())
  }

  @Test fun theSettingsSayHowToAllowIt() {
    rule.setContent { CocoTheme(AssistantBrand) { Column(Modifier.background(MaterialTheme.colorScheme.background)) { OtherAppsSection(Screen(ApplicationProvider.getApplicationContext<Application>())) } } }
    rule.onNodeWithText("Open the accessibility settings").assertIsDisplayed()
  }
}

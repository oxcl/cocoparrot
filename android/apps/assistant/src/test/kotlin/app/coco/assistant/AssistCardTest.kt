package app.coco.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.coco.assistant.call.CallState
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Problem
import app.coco.assistant.ui.AssistCard
import app.coco.assistant.ui.Waves
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.Line
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistCardTest {
  @get:Rule val compose = createComposeRule()
  private var state by mutableStateOf(CallState())
  private val done = ArrayList<String>()

  @Test fun `shows what is going on, and the one step that helps`() {
    compose.setContent {
      CocoTheme(AssistantBrand) {
        Column { AssistCard(state, Levels(), "Jarvis", { done += "mute" }, { done += "retry" }, { done += "app" }, { done += "settings" }, { done += "close" }, waves = Waves()) }
      }
    }
    compose.onNodeWithText("Listening while I connect").assertIsDisplayed()
    state = CallState(Phase.Live, listOf(Line(true, "Hello"), Line(true, "Psst", stranger = true)), working = true)
    compose.onNodeWithText("Hello").assertIsDisplayed()
    compose.onNodeWithText("Someone else").assertIsDisplayed()
    compose.onNodeWithText("Working on it").assertIsDisplayed()
    compose.onNodeWithText("Mute").performClick()
    state = CallState().ended(Problem.NoModel(null))
    compose.onNodeWithText("Install Coco Cloud").performClick()
    state = CallState().ended(Problem.Microphone)
    compose.onNodeWithText("Open settings").performClick()
    state = state.ended(Problem.Lost) // only a consequence
    compose.onNodeWithText("It can't hear you").assertIsDisplayed()
    state = CallState().ended()
    compose.onNodeWithText("Talk again").performClick()
    assertEquals(listOf("mute", "app", "settings", "retry"), done)
  }
}

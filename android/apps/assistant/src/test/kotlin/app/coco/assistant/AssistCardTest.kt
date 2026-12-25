package app.coco.assistant

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.coco.assistant.call.CallState
import app.coco.assistant.call.CallState.Turn
import app.coco.assistant.call.Levels
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Problem
import app.coco.assistant.data.Role
import app.coco.assistant.ui.AssistCard
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PeekScaffold
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId

/** The assistant's card with large text (1.3×) on a small screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class AssistCardTest {
  @get:Rule val rule = createComposeRule()

  @Test fun listensAtOnce_showsTheChat_andKeepsItsButtonsInSight() {
    var state by mutableStateOf(CallState())
    val pressed = mutableListOf<String>()
    rule.setContent {
      CocoTheme(AssistantBrand) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
          PeekScaffold({}) { AssistCard(state, Levels(), { pressed += "mute" }, { pressed += "stop" }, { pressed += "answer" }, { pressed += "again" }, { pressed += "app" }, {}, { pressed += "done" }) }
        }
      }
    }
    rule.onNodeWithText("Listening").assertIsDisplayed()
    rule.onNodeWithText("How can I help?").assertIsDisplayed()

    // A long talk: the newest words are in sight, and so are the buttons.
    val talk = List(12) { Turn(if (it % 2 == 0) Role.User else Role.Assistant, "Sentence $it, which is long enough for more than one line of the chat.") }
    state = CallState(Phase.Live, talk + Turn(Role.User, "And now", live = true))
    rule.onNodeWithText("And now").assertIsDisplayed()
    rule.onNodeWithText("Listening").assertIsDisplayed()
    rule.onNodeWithText("Mute").assertIsDisplayed().performClick()
    rule.onNodeWithText("Answer now").assertIsDisplayed().performClick()

    state = state.copy(asked = 1)
    rule.onNodeWithText("Thinking").assertIsDisplayed()
    rule.onNodeWithText("Mute").assertIsDisplayed()
    state = state.copy(speaking = true, note = CallState.Note.Again)
    rule.onNodeWithText("I missed that, please say it again").assertIsDisplayed()
    rule.onNodeWithText("Coco is speaking").assertIsDisplayed()
    rule.onNodeWithText("Stop").assertIsDisplayed().performClick()

    // The problem and its button stay whole under the long talk.
    state = state.ended(Problem.Offline)
    rule.onNodeWithText("Can't connect").assertIsDisplayed()
    rule.onNodeWithText("Try again").assertIsDisplayed().performClick()

    state = CallState().ended(Problem.ChatGpt)
    rule.onNodeWithText("Open Coco Assistant").assertIsDisplayed().performClick()

    val noon = LocalDate.now().atTime(12, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    state = CallState().ended(Problem.Limit(noon))
    rule.onNodeWithText("It's back at 12:05", substring = true).assertIsDisplayed()
    state = CallState().ended(Problem.Limit(noon + 3 * 86_400_000L))
    rule.onNodeWithText("It's back on ", substring = true).assertIsDisplayed()
    assertEquals(listOf("mute", "answer", "stop", "again", "app"), pressed)
  }
}

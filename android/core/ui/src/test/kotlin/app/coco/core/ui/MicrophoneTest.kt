package app.coco.core.ui

import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shared fields while somebody speaks into them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MicrophoneTest {
  @get:Rule val compose = createComposeRule()

  private class FakeMicrophone(val mode: Hearing) : Microphone {
    override var field by mutableStateOf<Any?>(null)
    override var hearing by mutableStateOf<Hearing?>(null)
    override val levels = mutableStateListOf(0.2f, 0.8f)
    var say: (String) -> Unit = {}
    override fun listen(field: Any, onText: (String) -> Unit) { this.field = field; hearing = mode; say = onText }
    override fun done() { if (hearing == Hearing.Recording) hearing = Hearing.Writing else cancel() }
    override fun cancel() { field = null; hearing = null }
  }

  private var text by mutableStateOf("Dear Ann,")
  private var sent = 0

  /** The [content] in an app with [mic]. */
  private fun show(mic: () -> Microphone?, content: @Composable () -> Unit) = compose.setContent {
    CocoTheme(CocoBrand("Coco", Icons.Outlined.Mic, Accents.Blue)) { CompositionLocalProvider(LocalMicrophone provides mic(), content = content) }
  }

  private fun composer(mic: Microphone) = show({ mic }) {
    MessageComposer(text, { text = it }, "Message", onSend = { sent++; text = "" })
  }

  @Test fun theWholeBarBecomesTheVoice() {
    text = ""
    val mic = FakeMicrophone(Hearing.Recording)
    composer(mic)
    compose.onNodeWithContentDescription("Speak").performClick()
    compose.onNodeWithContentDescription("Listening").assertExists()
    compose.onNode(hasSetTextAction()).assertDoesNotExist()
    compose.onNodeWithContentDescription("Send").assertDoesNotExist()
    compose.onNodeWithContentDescription("Write it down").performClick()
    compose.onNodeWithContentDescription("Writing it down").assertExists()
    compose.runOnIdle { mic.say("How are you?"); mic.cancel() }
    compose.onNodeWithText("How are you?").assertExists()
    compose.onNodeWithContentDescription("Send").assertExists()
    assertEquals(0, sent)
  }

  @Test fun theMicrophoneIsSendWhileThereIsText() {
    text = ""
    composer(FakeMicrophone(Hearing.Live))
    compose.onNodeWithContentDescription("Send").assertDoesNotExist()
    compose.onNode(hasSetTextAction()).performTextInput("Hi")
    compose.onNodeWithContentDescription("Speak").assertDoesNotExist()
    compose.onNodeWithContentDescription("Send").performClick()
    compose.runOnIdle { assertEquals(1, sent) }
    compose.onNodeWithContentDescription("Send").assertDoesNotExist()
    compose.onNodeWithContentDescription("Speak").assertExists()
  }

  /** What is written right to left starts at the right end of the bar. */
  @Test fun aTextIsAsWideAsTheBar() {
    text = "سلام"
    composer(FakeMicrophone(Hearing.Live))
    val field = compose.onNode(hasSetTextAction())
    val laidOut = mutableListOf<TextLayoutResult>()
    field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laidOut) }
    val padding = with(compose.density) { 36.dp.toPx() }
    assertEquals(field.fetchSemanticsNode().size.width - padding, laidOut.single().size.width.toFloat(), 3f)
  }

  @Test fun whatIsAttachedGoesWithoutText() {
    text = ""
    var attached by mutableStateOf(false)
    show({ null }) {
      MessageComposer(text, { text = it }, "Message", onSend = { sent++ }, onAttach = { attached = true }, attached = if (attached) ({ Text("A picture") }) else null)
    }
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    compose.onNodeWithContentDescription("Attach").performClick()
    compose.onNodeWithText("A picture").assertExists()
    compose.onNodeWithContentDescription("Send").performClick()
    assertEquals(1, sent)
  }

  @Test fun aCancelledRecordingLeavesNothing() {
    text = ""
    composer(FakeMicrophone(Hearing.Recording))
    compose.onNodeWithContentDescription("Speak").performClick()
    compose.onNodeWithContentDescription("Cancel the recording").performClick()
    compose.onNodeWithContentDescription("Speak").assertExists()
    compose.runOnIdle { assertEquals("", text) }
  }

  @Test fun liveWordsAppearInTheFieldUntilSomethingIsTyped() {
    text = ""
    val mic = FakeMicrophone(Hearing.Live)
    composer(mic)
    // The round button stays the microphone while the words come.
    compose.onNodeWithContentDescription("Speak").performClick()
    compose.runOnIdle { mic.say("Hello") }
    compose.onNodeWithContentDescription("Send").assertDoesNotExist()
    compose.onNodeWithContentDescription("Stop listening").performClick()
    compose.onNodeWithContentDescription("Send").performClick()
    compose.onNodeWithContentDescription("Speak").performClick()
    compose.runOnIdle { mic.say("How are") }
    compose.onNodeWithText("How are").performTextInput("!")
    compose.runOnIdle { assertNull(mic.hearing); assertEquals(1, sent) }
    compose.onNodeWithContentDescription("Send").assertExists()
  }

  @Test fun aSearchIsSpokenAfreshAndWithoutTheFullStop() {
    val mic = FakeMicrophone(Hearing.Live)
    show({ mic }) { SearchInputBar(text, { text = it }, "Search", leading = {}) }
    compose.onNodeWithContentDescription("Speak").performClick()
    compose.runOnIdle { mic.say("Coffee in Yerevan."); assertEquals("Coffee in Yerevan", text) }
  }

  @Test fun onlyLongFieldsAndOnlyWhereTheAppHasAMicrophone() {
    var mic by mutableStateOf<Microphone?>(null)
    show({ mic }) {
      Column {
        CocoTextField(text, { text = it }, minLines = 3)
        CocoTextField("", {}, label = { Text("Name") })
      }
    }
    compose.onNodeWithContentDescription("Speak").assertDoesNotExist()
    compose.runOnIdle { mic = FakeMicrophone(Hearing.Recording) }
    compose.onNodeWithContentDescription("Speak").performClick() // the only one
    compose.onNodeWithContentDescription("Listening").assertExists()
    compose.onNodeWithText("Dear Ann,").assertExists()
  }

  /** Sound that comes four pieces at a time: the wave neither stops nor jumps, and doesn't fall behind. */
  @Test fun theWaveRunsEvenlyWhenTheSoundComesInBursts() {
    var at = -3f
    val frame = 1000f / 60
    val steps = (0 until 1200).map { i ->
      val before = at
      at = waveAt(at, (i * frame / LEVEL_MS).toInt() / 4 * 4, frame)
      at - before
    }.drop(300)
    val even = frame / LEVEL_MS
    assertTrue("${steps.min()} to ${steps.max()}, not $even", steps.min() > even * 0.6f && steps.max() < even * 1.4f)
    assertTrue(1200 * frame / LEVEL_MS - at < 8)
  }

  @Test fun whatIsSaidGoesBehindWhatIsThere() {
    assertEquals("a b", spoken("a", "b"))
    assertEquals("a\nb", spoken("a\n", "b"))
    assertEquals("b", spoken("", "b"))
    assertEquals("a", spoken("a", ""))
  }
}

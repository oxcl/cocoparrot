package app.coco.core.ui

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class EmojiTest {
  @get:Rule val compose = createComposeRule()
  private val context get() = ApplicationProvider.getApplicationContext<Application>()

  @Before fun everyPicture() { EmojiBook.drawn = { true } }

  @Test fun theListHasEveryGroup_andOnlyWhatThePhoneCanDraw() {
    val lines = context.assets.open("emoji.txt").bufferedReader().readLines()
    val all = readEmoji(lines.asSequence()) { true }
    assertEquals(9, all.size)
    assertEquals("grinning face", all.first().emoji.first().name)
    assertEquals(all.sumOf { it.emoji.size }, all.flatMap { it.emoji }.map { it.text }.toSet().size)
    assertTrue(all.flatMap { it.emoji }.all { it.tones.isEmpty() || it.tones.size == 5 })
    assertEquals(listOf("Flags"), readEmoji(lines.asSequence()) { it == "🇦🇲" }.map { it.name })
  }

  @Test fun anEmojiGoesWhereTheCursorIs_andLeavesWhole() {
    val text = TextFieldValue("ab", TextRange(1)).insert("👍🏽")
    assertEquals("a👍🏽b", text.text)
    assertEquals("ab", text.backspace().text)
    assertEquals("x", TextFieldValue("abc", TextRange(0, 3)).insert("x").text)
    assertEquals("", TextFieldValue("abc", TextRange(0, 3)).backspace().text)
    assertEquals("ab", TextFieldValue("ab", TextRange(0)).backspace().text)
  }

  @Test fun theLastOnesUsedComeFirst() {
    listOf("😀", "👍", "😀").forEach { EmojiBook.used(context, it) }
    assertEquals(listOf("😀", "👍"), EmojiBook.recent(context))
  }

  @Test fun theSmileyOpensThem() {
    EmojiBook.used(context, "👍")
    var text by mutableStateOf("Hi")
    compose.setContent {
      CocoTheme(CocoBrand("Coco", Icons.Outlined.Mic, Accents.Blue)) { MessageComposer(text, { text = it }, "Message", onSend = {}, emoji = true) }
    }
    compose.onNodeWithContentDescription("Emoji").performClick()
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("👍").assertExists() }.isSuccess }
    compose.onNodeWithContentDescription("👍").performClick()
    compose.runOnIdle { assertEquals("Hi👍", text) }
    compose.onNodeWithContentDescription("Delete").performClick()
    compose.runOnIdle { assertEquals("Hi", text) }
    compose.onNodeWithContentDescription("Keyboard").assertExists()
  }

  @Test fun aHeldHandOffersItsSkinTones_andKeepsTheOneChosen() {
    var picked = ""
    compose.setContent { CocoTheme(CocoBrand("Coco", Icons.Outlined.Mic, Accents.Blue)) { EmojiPanel({ picked = it }, {}, searching = false, onSearch = {}) } }
    compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("People & Body").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription("People & Body").performClick()
    compose.onNodeWithContentDescription("waving hand").performSemanticsAction(SemanticsActions.OnLongClick)
    compose.onAllNodesWithContentDescription("waving hand").apply { assertCountEquals(7) }[6].performClick()
    compose.runOnIdle { assertEquals("👋🏿", picked) }
    compose.onNodeWithContentDescription("waving hand").performClick()
    compose.runOnIdle { assertEquals("👋🏿", picked); assertEquals(listOf("👋🏿"), EmojiBook.recent(context)) }
  }

  @Test fun aSearchFindsNamesFirst_thenOtherWords() {
    val all = readEmoji(context.assets.open("emoji.txt").bufferedReader().readLines().asSequence()) { true }
    fun found(q: String) = all.search(q).map { it.text }
    assertEquals("🎂", found("birthday").first())
    assertTrue("😂" in found("lol"))
    assertEquals("❤️", found("Red  HEART").first())
    assertEquals(listOf("🇦🇲"), found("armen"))
    assertEquals("👍", found("thumb").first())
    assertEquals(emptyList<String>(), found("qqqq"))
    assertEquals(emptyList<String>(), found(" "))
  }

  @Test fun fromTheSearchOneGoesIntoTheMessage_andOneSwipesBetweenTheGroups() {
    var text by mutableStateOf("Hi")
    compose.setContent {
      CocoTheme(CocoBrand("Coco", Icons.Outlined.Mic, Accents.Blue)) { MessageComposer(text, { text = it }, "Message", onSend = {}, emoji = true) }
    }
    compose.onNodeWithContentDescription("Emoji").performClick()
    compose.waitUntil(5_000) { compose.onAllNodesWithText("Search emoji").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription("Smileys & Emotion").assertIsSelected()
    compose.onNodeWithContentDescription("grinning face").performTouchInput { swipeLeft(startX = 300f, endX = 10f) }
    compose.waitForIdle()
    compose.onNodeWithContentDescription("People & Body").assertIsSelected()
    compose.onNodeWithText("Search emoji").performClick()
    compose.onNode(hasSetTextAction() and isFocused()).performTextInput("birthday")
    compose.onNodeWithContentDescription("birthday cake").performClick()
    compose.runOnIdle { assertEquals("Hi🎂", text) }
    compose.onNodeWithContentDescription("All emoji").performClick()
    compose.onNodeWithContentDescription("People & Body").assertExists()
  }
}

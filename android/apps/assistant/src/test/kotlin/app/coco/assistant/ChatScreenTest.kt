package app.coco.assistant

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.chat.ChatModel
import app.coco.assistant.data.AssistantApi
import app.coco.assistant.ui.ChatScreen
import app.coco.assistant.ui.dayGroup
import app.coco.core.network.BearerTokenProvider
import app.coco.core.ui.CocoTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.Collections

/** Writing with Coco, with large text (1.3×) on a small screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class ChatScreenTest {
  @get:Rule val rule = createComposeRule()
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private val signedIn = object : BearerTokenProvider {
    override suspend fun accessToken() = "t"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }
  private val asked = Collections.synchronizedList(mutableListOf<String>())
  private val conversations = Collections.synchronizedList(mutableListOf("""{"id":"c1","title":"Baking a cake","summary":"","updatedAt":${System.currentTimeMillis()}}"""))
  @Volatile private var answer = ByteChannel()
  /** What the server has kept of what was written since. */
  @Volatile private var later = ""
  private val server = MockEngine { request ->
    val path = request.url.encodedPath.removePrefix("/api/v1/")
    when {
      path == "chat" -> {
        asked += request.body.toByteArray().decodeToString()
        respond(answer, headers = headersOf(HttpHeaders.ContentType, "application/x-ndjson"))
      }
      request.method == HttpMethod.Delete -> {
        conversations.clear()
        respond("", HttpStatusCode.NoContent)
      }
      path == "conversations" -> respond("""{"conversations":$conversations}""", headers = json)
      path == "conversations/c1" -> respond("""{"id":"c1","messages":[{"role":"user","text":"How do I bake?","at":1},{"role":"assistant","text":"With **three** eggs","at":5}$later],"steps":[{"id":"s1","at":2,"ms":1500,"name":"phone__open_app","input":"{\"name\":\"Recipes\"}","ok":false,"output":"There is no app called Recipes","picture":false}]}""", headers = json)
      else -> respond("""{"error":"not_found"}""", HttpStatusCode.NotFound, json)
    }
  }
  private val model by lazy { ChatModel(ApplicationProvider.getApplicationContext<Application>(), AssistantApi({ "https://assistant.test" }, signedIn, server), { Phone.Outcome(true, "Done") }) { "Be Fred" } }

  private fun there(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
  private fun waitFor(text: String) = rule.waitUntil(5_000) { there(text) }
  private fun untilAnswered() = rule.waitUntil(5_000) {
    rule.waitForIdle() // lets the main thread work
    !model.state.answering
  }
  private fun tell(text: String) = runBlocking { answer.writeStringUtf8(text + "\n"); answer.flush() }
  private fun write(text: String) {
    rule.onNode(hasSetTextAction()).performTextInput(text)
    rule.onNodeWithContentDescription("Send").performClick()
  }

  private fun show() = rule.setContent {
    CocoTheme(AssistantBrand) {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) { ChatScreen(model, onSettings = {}) }
    }
  }

  @Test fun anEarlierConversationGoesOn_andCanBeDeleted() {
    show()
    rule.onNodeWithText("How can I help?").assertIsDisplayed()
    rule.onNodeWithContentDescription("Menu").performClick()
    waitFor("Baking a cake")
    rule.onNodeWithText("Today").assertIsDisplayed()
    rule.onNodeWithText("Baking a cake").performClick()
    waitFor("With three eggs")
    assertEquals(listOf(1), model.state.steps.keys.toList()) // between the question and the answer
    rule.onNodeWithText("1.5 s").assertIsDisplayed()
    rule.onNodeWithText("Open Recipes").performClick()
    waitFor("There is no app called Recipes")

    write("How long?")
    waitFor("Thinking…")
    tell("""{"type":"speaking","role":"assistant","text":"For "}""")
    tell("""{"type":"speaking","role":"assistant","text":"an hour"}""")
    waitFor("For an hour")
    rule.onNodeWithContentDescription("Stop").assertIsDisplayed()
    tell("""{"type":"said","role":"assistant","text":"For an hour."}""")
    later = """,{"role":"user","text":"How long?","at":6},{"role":"assistant","text":"For an hour.","at":7}"""
    answer.close()
    waitFor("For an hour.")
    untilAnswered()
    assertTrue(asked.single(), asked.single().startsWith("""{"conversation":"c1","text":"How long?",""") && asked.single().endsWith(""""prompt":"Be Fred"}"""))

    rule.onNodeWithContentDescription("Delete this conversation").performClick()
    rule.onNodeWithText("Delete").performClick()
    waitFor("How can I help?")
    assertTrue(!there("Baking a cake"))
  }

  @Test fun aQuestionWithoutAnAnswerComesBack() {
    show()
    write("Hello?")
    waitFor("Thinking…")
    tell("""{"type":"error","reason":"login"}""")
    answer.close()
    waitFor("Connect ChatGPT")
    assertEquals("Hello?", model.draft)
    assertEquals(0, model.state.turns.size)

    // Stopped half-way, what is there stays.
    answer = ByteChannel()
    rule.onNodeWithContentDescription("Send").performClick()
    tell("""{"type":"speaking","role":"assistant","text":"Half"}""")
    waitFor("Half")
    rule.onNodeWithContentDescription("Stop").performClick()
    untilAnswered()
    assertEquals(listOf("Hello?", "Half"), model.state.turns.map { it.text })
    assertEquals("", model.draft)
  }

  @Test fun anAnswerGoesOnWhileAnotherConversationIsOpen() {
    show()
    write("Long story")
    waitFor("Thinking…")
    val first = model.state.id
    rule.runOnUiThread { model.open("c1") }
    waitFor("With three eggs")
    tell("""{"type":"speaking","role":"assistant","text":"Once upon a time"}""")
    rule.waitForIdle()
    assertTrue(!there("Once upon"))
    rule.runOnUiThread { model.open(first) }
    waitFor("Once upon a time")
    answer.close()
    untilAnswered()
  }

  @Test fun conversationsAreListedByDay() {
    val day = 86_400_000L
    val now = 100 * day + day / 2
    assertEquals(listOf("Today", "Yesterday", "Last week", "Older"), listOf(0, 1, 7, 8).map { dayGroup(now - it * day, now, ZoneId.of("UTC")) })
  }
}

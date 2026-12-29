package app.coco.assistant

import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.LimitReached
import app.coco.assistant.account.LiveState
import app.coco.assistant.account.NotConnected
import app.coco.assistant.account.openAiClient
import app.coco.assistant.call.Helper
import app.coco.assistant.call.Tool
import app.coco.assistant.call.interrupted
import app.coco.assistant.call.split
import app.coco.assistant.voice.Line
import app.coco.core.auth.TokenCipher
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.common.MemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.content.TextContent
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** The login, and the helper on it, against a made-up OpenAI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallTest {
  private object Plain : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private val store = MemoryKeyValueStore()
  private val asked = ArrayList<HttpRequestData>()
  private fun client(answer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) = openAiClient(MockEngine { asked += it; answer(it) })
  private fun HttpRequestData.body() = (body as TextContent).text
  private val now = 1_000_000_000_000L

  /** What Coco Cloud was told it lent in vain, and what it lends. */
  private val refused = ArrayList<String?>()
  private var lent: () -> LiveAccess = { LiveAccess("good${refused.size}", "a1", now + 3_600_000) }
  private fun CoroutineScope.chatGpt() = ChatGpt(store, Plain, this, { now }) { refused += it; lent() }

  @Test fun `what Coco Cloud lends is kept until it is over or refused`() = runBlocking {
    val chatGpt = chatGpt()
    assertEquals(mapOf("Authorization" to "Bearer good1", "chatgpt-account-id" to "a1"), chatGpt.headers())
    assertEquals(LiveState.In, chatGpt.state.value)
    assertEquals("Bearer good1", chatGpt().headers()["Authorization"]) // also after a restart
    assertEquals("Bearer good2", chatGpt.headers(refused = "Bearer good1")["Authorization"])
    assertEquals("Bearer good2", chatGpt.headers(refused = "Bearer good1")["Authorization"]) // somebody else had it renewed
    assertEquals(listOf(null, "good1"), refused)
    lent = { LiveAccess("short", "a1", now + 60_000) }
    chatGpt.headers(refused = "Bearer good2")
    chatGpt.headers()
    assertEquals(4, refused.size)
  }

  @Test fun `turned off in Coco Cloud it is over, without a connection it stays`() = runBlocking {
    val chatGpt = CoroutineScope(Dispatchers.Default + SupervisorJob()).chatGpt()
    chatGpt.headers()
    lent = { throw IOException("offline") }
    assertThrows(IOException::class.java) { runBlocking { chatGpt.headers(refused = "Bearer good1") } }
    assertEquals(LiveState.In, chatGpt.state.value)
    lent = { throw NoLiveModelException("It is off.") }
    assertEquals("It is off.", assertThrows(NotConnected::class.java) { runBlocking { chatGpt.headers(refused = "Bearer good1") } }.message)
    assertEquals(LiveState.Out("It is off."), chatGpt.state.value)
    assertEquals(null, store.getString("login"))
  }

  @Test fun `the helper uses a tool and says whole sentences`() = runBlocking {
    fun events(vararg data: String) = data.joinToString("\n\n", postfix = "\n\n") { "data: $it" }
    val call = """{"type":"function_call","id":"f1","call_id":"c1","name":"flashlight","arguments":"{\"on\":true}"}"""
    val http = client {
      respond(
        if (asked.size == 1) events("""{"type":"response.output_item.done","item":$call}""", """{"type":"response.completed"}""")
        else events(
          """{"type":"response.output_text.delta","delta":"It's on."}""", """{"type":"response.output_text.delta","delta":" Anything"}""",
          """{"type":"response.output_text.delta","delta":" else?"}""", """{"type":"response.output_item.done","item":{"type":"message"}}""", """{"type":"response.completed"}""",
        ),
      )
    }
    val said = ArrayList<String>()
    val done = ArrayList<String>()
    val helper = Helper(http, chatGpt(), listOf(Tool("flashlight", "The light") { done += it.toString(); "The flashlight is on" }))
    helper.help("Light, please", listOf(Line(true, "Hi"), Line(false, "Hello there", heard = "Hello"), Line(true, "Not me", stranger = true)), "Be brief") { said += it }
    assertEquals(listOf("It's on.", " Anything else?"), said)
    assertEquals(listOf("""{"on":true}"""), done)
    val second = asked.last().body()
    assertTrue("The flashlight is on" in second && "Hello—" in second && "Light, please" in second)
    assertTrue("Not me" !in second && "\"f1\"" !in second)
  }

  @Test fun `the plan's limit is told apart`() {
    val http = client { respond("""{"error":{"type":"usage_limit_reached","resets_at":1700000000}}""", HttpStatusCode.TooManyRequests) }
    val helper = Helper(http, CoroutineScope(Dispatchers.Default).chatGpt(), emptyList())
    assertEquals(1_700_000_000_000L, assertThrows(LimitReached::class.java) { runBlocking { helper.help("x", emptyList(), "") {} } }.until)
  }

  @Test fun `a long text goes in parts, never inside a character`() {
    val text = "Բարև 😀 ".repeat(100)
    val parts = split(text)
    assertEquals(text, parts.joinToString(""))
    assertTrue(parts.all { it.encodeToByteArray().size <= 500 && '\uFFFD' !in it.encodeToByteArray().decodeToString() })
    assertEquals(emptyList<String>(), split(""))
    assertTrue("\"One\"" in interrupted("One"))
  }
}

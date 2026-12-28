package app.coco.cloud.cloudflare

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseQueryString
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ChatGptSignInTest {
  /** What it answers when asked whether the code was entered, one after the other; the last one stays. */
  private var answers = listOf(403)
  private val login = """{"access":"a","refresh":"r","accountId":"acc"}"""

  private val openAi = MockEngine { req ->
    val body = req.body.toByteArray().decodeToString()
    when (req.url.encodedPath) {
      "/api/accounts/deviceauth/usercode" -> respond("""{"device_auth_id":"d","user_code":"AB-CD","interval":"5"}""")
      "/api/accounts/deviceauth/token" -> {
        assertTrue(body, "\"d\"" in body && "AB-CD" in body)
        val status = answers.first()
        if (answers.size > 1) answers = answers.drop(1)
        if (status == 0) throw java.io.IOException("in the background")
        respond("""{"authorization_code":"c","code_verifier":"v"}""", HttpStatusCode.fromValue(status))
      }
      "/oauth/token" -> {
        val form = parseQueryString(body)
        assertEquals(listOf("c", "v"), listOf(form["code"], form["code_verifier"]))
        val claims = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"https://api.openai.com/auth":{"chatgpt_account_id":"acc"}}""".encodeToByteArray())
        respond("""{"access_token":"a","refresh_token":"r","id_token":"x.$claims.x"}""")
      }
      else -> error(req.url)
    }
  }

  private fun TestScope.signIn() = ChatGptSignIn(openAi, backgroundScope) { currentTime }

  @Test fun theCodeIsShown_andTheLoginGivenOnceItIsEntered() = runTest {
    answers = listOf(403, 0, 404, 200)
    val chatGpt = signIn()
    var got: String? = null
    chatGpt.signIn { got = it }
    assertEquals("AB-CD", chatGpt.state.first { it.code != null }.code)
    chatGpt.state.first { !it.waiting }
    assertEquals(login, got)
    assertNull(chatGpt.state.value.error)
  }

  @Test fun aCodeThatIsTooOld_orRefused_saysSo() = runTest {
    val chatGpt = signIn()
    chatGpt.signIn { error("nobody entered it") }
    assertTrue("too old" in chatGpt.state.first { it.error != null }.error!!)
    answers = listOf(500)
    chatGpt.signIn { error("refused") }
    assertTrue("refused" in chatGpt.state.first { it.error != null }.error!!)
    chatGpt.stop()
    assertEquals(ChatGptState(), chatGpt.state.value)
  }
}

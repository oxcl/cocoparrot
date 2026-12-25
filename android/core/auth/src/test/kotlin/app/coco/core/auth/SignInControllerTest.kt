package app.coco.core.auth

import app.coco.core.network.ApiException
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInControllerTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** Coco Auth with 2FA on: password "pw", code "123456", recovery code "abcd-efgh"; [expired] codes are too late. */
  private fun mfaServer(expired: Boolean = false) = MockEngine { req ->
    val body = String(req.body.toByteArray())
    when (req.url.encodedPath) {
      "/v1/login" ->
        if (body.contains("\"password\":\"pw\"")) respond("""{"mfaRequired":true,"mfaToken":"m1","methods":["totp","recovery"]}""", headers = json)
        else respond("""{"error":"invalid_credentials"}""", HttpStatusCode.Unauthorized, json)
      "/v1/login/mfa" -> when {
        expired -> respond("""{"error":"mfa_expired"}""", HttpStatusCode.Unauthorized, json)
        body.contains("\"code\":\"123456\"") || body.contains("\"code\":\"abcd-efgh\"") -> respond(tokenJson("a1", "r1"), headers = json)
        else -> respond("""{"error":"invalid_code"}""", HttpStatusCode.Unauthorized, json)
      }
      "/v1/logout" -> respond("", HttpStatusCode.NoContent)
      else -> error("unexpected ${req.url}")
    }
  }

  private fun account(engine: MockEngine) = CocoAccount(newStore(), "messenger", "Test", engine = engine)

  private suspend fun SignInController.settled() = withTimeout(5_000) { state.first { !it.busy } }

  @Test fun passwordThenCode_signsIn_andRunsAfterSignIn() = runBlocking {
    val account = account(mfaServer())
    var registered: AuthUser? = null
    val c = SignInController(account, scope, "Coco Messenger") { registered = it }

    c.signIn("ann", "wrong")
    assertEquals("Wrong username or password.", c.settled().error)
    assertEquals(SignInController.Step.Credentials, c.state.value.step)

    c.signIn("ann", "pw")
    val code = c.settled()
    assertEquals(SignInController.Step.Code, code.step)
    assertEquals(listOf("totp", "recovery"), code.methods)
    assertTrue(account.state.value is AccountState.SignedOut)

    c.submitCode("000000")
    assertEquals("That code didn't work. Check the code and try again.", c.settled().error)
    assertEquals(SignInController.Step.Code, c.state.value.step) // still on the code step

    c.submitCode("123 456")
    val done = c.settled()
    assertEquals(SignInController.Step.Done, done.step)
    assertEquals("ann", done.user!!.username)
    assertEquals("ann", registered!!.username)
    assertTrue(account.isSignedIn)
  }

  @Test fun aRecoveryCodeWorksInTheSameField() = runBlocking {
    val account = account(mfaServer())
    val c = SignInController(account, scope, "Coco Mail")
    c.signIn("ann", "pw"); c.settled()
    c.submitCode("abcd-efgh")
    assertEquals(SignInController.Step.Done, c.settled().step)
  }

  @Test fun anExpiredChallenge_goesBackToThePassword() = runBlocking {
    val c = SignInController(account(mfaServer(expired = true)), scope, "Coco Mail")
    c.signIn("ann", "pw"); c.settled()
    c.submitCode("123456")
    val s = c.settled()
    assertEquals(SignInController.Step.Credentials, s.step)
    assertEquals("That took too long. Sign in again.", s.error)
  }

  @Test fun whenTheAppCantFinishSetup_theSignInIsUndone() = runBlocking {
    val engine = MockEngine { req ->
      when (req.url.encodedPath) {
        "/v1/login" -> respond(tokenJson("a1", "r1"), headers = json)
        else -> respond("", HttpStatusCode.NoContent)
      }
    }
    val account = account(engine)
    val c = SignInController(account, scope, "Coco Messenger") {
      throw ApiException(403, "app_not_allowed", "not allowed")
    }
    c.signIn("ann", "pw")
    val s = c.settled()
    assertEquals(SignInController.Step.Credentials, s.step)
    assertEquals("This Coco account doesn't have access to Coco Messenger. Ask the owner to give you access.", s.error)
    assertTrue(!account.isSignedIn)
    assertNull(s.user)
  }

  /** Coco Auth that knows the code "hop_1" for Pills. */
  private fun codeServer() = MockEngine { req ->
    val body = String(req.body.toByteArray())
    when (req.url.encodedPath) {
      "/v1/login/app-code" ->
        if (body.contains("\"code\":\"hop_1\"") && body.contains("\"app\":\"pills\"")) respond(tokenJson("a1", "r1"), headers = json)
        else respond("""{"error":"code_expired"}""", HttpStatusCode.Unauthorized, json)
      else -> error("unexpected ${req.url}")
    }
  }

  private class FakePhone(val answer: (String) -> String) : PhoneSignIn {
    override suspend fun accounts(authUrl: String) =
      if (authUrl == DEFAULT_URLS.authUrl) listOf(PhoneAccount("ann", "Coco Mail", "mail.signin")) else emptyList()
    override suspend fun code(account: PhoneAccount, app: String) = answer(app)
  }

  @Test fun anAccountOnThePhone_signsInWithOneTap() = runBlocking {
    val account = CocoAccount(newStore(), "pills", "Test", engine = codeServer())
    val c = SignInController(account, scope, "Coco Pills", FakePhone { app -> if (app == "pills") "hop_1" else "wrong" })
    assertTrue(c.state.value.looking)
    c.findPhoneAccounts()
    assertTrue(!c.state.value.looking)
    c.continueAs(c.state.value.phoneAccounts.single())
    assertEquals(SignInController.Step.Done, c.settled().step)
    assertTrue(account.isSignedIn)
  }

  @Test fun anAccountThatWasSignedOutMeanwhile_isNoLongerOffered() = runBlocking {
    val account = CocoAccount(newStore(), "pills", "Test", engine = codeServer())
    val c = SignInController(account, scope, "Coco Pills", FakePhone { throw ApiException(401, "invalid_grant", "gone") })
    c.findPhoneAccounts()
    c.continueAs(c.state.value.phoneAccounts.single())
    val s = c.settled()
    assertEquals(emptyList<PhoneAccount>(), s.phoneAccounts)
    assertTrue(s.error != null && !account.isSignedIn)
  }

  @Test fun accountsOfAnotherServer_areNotOffered() = runBlocking {
    val account = CocoAccount(newStore(), "pills", "Test", engine = codeServer())
    account.servers = ServerUrls("https://other.test", "https://app.test")
    val c = SignInController(account, scope, "Coco Pills", FakePhone { "hop_1" })
    c.findPhoneAccounts()
    assertEquals(emptyList<PhoneAccount>(), c.state.value.phoneAccounts)
  }

  @Test fun emptyFields_areCaughtBeforeAnyRequest() = runBlocking {
    val c = SignInController(account(MockEngine { error("no request expected") }), scope, "Coco Mail")
    c.signIn(" ", "")
    assertEquals("Enter your username and password.", c.state.value.error)
  }
}

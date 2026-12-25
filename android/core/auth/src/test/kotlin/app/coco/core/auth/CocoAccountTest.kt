package app.coco.core.auth

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoHttp
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class CocoAccountTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private var now = 1_000_000_000L

  /** One mock for both servers: auth.test (Coco Auth) and app.test (a product backend that wants a fresh token). */
  private class Servers(
    val auth: suspend MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    val validToken: () -> String,
  ) {
    val productAuth: MutableList<String?> = Collections.synchronizedList(mutableListOf())
  }

  private fun engine(s: Servers) = MockEngine { req ->
    if (req.url.host == "auth.test") s.auth(this, req)
    else {
      s.productAuth += req.headers[HttpHeaders.Authorization]
      if (req.headers[HttpHeaders.Authorization] == "Bearer ${s.validToken()}") respond("""{"ok":true}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
      else respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.ContentType, "application/json"))
    }
  }

  private fun signedInStore(kv: MemoryKeyValueStore = MemoryKeyValueStore(), access: String = "old", refresh: String = "r1", expiresIn: Long = 600_000) =
    newStore(kv).also { it.session = StoredSession(access, refresh, now + expiresIn, "s1", ANN) }

  private fun account(store: SecureTokenStore, engine: MockEngine) =
    CocoAccount(store, app = "mail", clientName = "Pixel 9 (Coco Mail)", engine = engine, clock = { now })

  // ---------- Sign-in ----------

  @Test fun signIn_withoutMfa_storesTokens_andSignsIn() = runBlocking {
    val store = newStore()
    var body = ""
    val engine = MockEngine { req ->
      assertEquals("https://auth.test/v1/login", req.url.toString())
      assertNull(req.headers[HttpHeaders.Authorization])
      body = String(req.body.toByteArray())
      respond(tokenJson("a1", "r1", expiresIn = 900), headers = json)
    }
    val account = account(store, engine)
    val step = account.signIn(" ann ", "correct horse battery")
    assertTrue(step is SignInStep.Done)
    assertEquals("""{"username":"ann","password":"correct horse battery","app":"mail","client":{"kind":"android","name":"Pixel 9 (Coco Mail)"}}""", body)
    assertEquals(AccountState.SignedIn((step as SignInStep.Done).user), account.state.value)
    assertEquals("a1", store.session!!.accessToken)
    assertEquals(now + 900_000, store.session!!.expiresAt)
    assertEquals("s1", account.sessionId)
  }

  @Test fun signIn_withMfa_needsTheCode_thenCompletes() = runBlocking {
    val store = newStore()
    val seen = mutableListOf<String>()
    val engine = MockEngine { req ->
      seen += req.url.encodedPath + " " + String(req.body.toByteArray())
      when (req.url.encodedPath) {
        "/v1/login" -> respond("""{"mfaRequired":true,"mfaToken":"m1","methods":["totp","recovery"]}""", headers = json)
        else -> respond(tokenJson("a1", "r1"), headers = json)
      }
    }
    val account = account(store, engine)
    val step = account.signIn("ann", "pw")
    assertEquals(SignInStep.NeedsCode("m1", listOf("totp", "recovery")), step)
    assertTrue(account.state.value is AccountState.SignedOut)
    assertNull(store.session)
    val user = account.completeSignIn("m1", " 123 456 ")
    assertEquals("ann", user.username)
    assertEquals("""/v1/login/mfa {"mfaToken":"m1","code":"123456"}""", seen[1])
    assertTrue(account.isSignedIn)
  }

  @Test fun wrongPassword_isAnApiExceptionWithTheCode() = runBlocking {
    val engine = MockEngine { respond("""{"error":"invalid_credentials"}""", HttpStatusCode.Unauthorized, json) }
    try {
      account(newStore(), engine).signIn("ann", "nope")
      fail()
    } catch (e: ApiException) {
      assertEquals("invalid_credentials", e.code)
    }
  }

  // ---------- Refresh ----------

  @Test fun concurrent401s_causeExactlyOneRefresh() = runBlocking(Dispatchers.Default) {
    val refreshes = AtomicInteger()
    var valid = "old-but-revoked-elsewhere"
    val servers = Servers(
      auth = { req ->
        assertEquals("/v1/token", req.url.encodedPath)
        assertEquals("""{"refreshToken":"r1"}""", String(req.body.toByteArray()))
        refreshes.incrementAndGet()
        delay(100) // let every other request hit its 401 meanwhile
        respond(tokenJson("new", "r2"), headers = headersOf(HttpHeaders.ContentType, "application/json"))
      },
      validToken = { valid },
    )
    valid = "new"
    val store = signedInStore()
    val engine = engine(servers)
    val account = account(store, engine)
    val product = CocoHttp.client("https://app.test", engine, account)
    (1..12).map { async { product.get("api/thing") } }.awaitAll()
    assertEquals(1, refreshes.get())
    assertEquals(12, servers.productAuth.count { it == "Bearer old" })
    assertEquals(12, servers.productAuth.count { it == "Bearer new" })
    assertEquals("r2", store.session!!.refreshToken)
  }

  @Test fun refreshSuperseded409_rereadsTheStore_andUsesTheWinnersTokens() = runBlocking {
    val kv = MemoryKeyValueStore()
    val store = signedInStore(kv)
    var refreshes = 0
    val servers = Servers(
      auth = {
        refreshes++
        // Another process (say the push service) refreshed with the same token a moment earlier and stored the result.
        newStore(kv).session = StoredSession("winner", "r2", now + 900_000, "s1", ANN)
        respond("""{"error":"refresh_superseded"}""", HttpStatusCode.Conflict, headersOf(HttpHeaders.ContentType, "application/json"))
      },
      validToken = { "winner" },
    )
    val engine = engine(servers)
    val account = account(store, engine)
    CocoHttp.client("https://app.test", engine, account).get("api/thing")
    assertEquals(1, refreshes)
    assertEquals(listOf("Bearer old", "Bearer winner"), servers.productAuth.toList())
    assertTrue(account.isSignedIn)
  }

  @Test fun refreshSuperseded409_withNothingNewYet_retriesTheRefresh() = runBlocking {
    var refreshes = 0
    val servers = Servers(
      auth = {
        refreshes++
        if (refreshes == 1) respond("""{"error":"refresh_superseded"}""", HttpStatusCode.Conflict, headersOf(HttpHeaders.ContentType, "application/json"))
        else respond(tokenJson("new", "r2"), headers = headersOf(HttpHeaders.ContentType, "application/json"))
      },
      validToken = { "new" },
    )
    val engine = engine(servers)
    val account = account(signedInStore(), engine)
    CocoHttp.client("https://app.test", engine, account).get("api/thing")
    assertEquals(2, refreshes)
    assertEquals("Bearer new", servers.productAuth.last())
  }

  @Test fun aRefreshIsFinished_andItsTokensKept_whenWhoeverAskedIsGone() = runBlocking {
    val asked = CompletableDeferred<Unit>()
    val answer = CompletableDeferred<Unit>()
    val store = signedInStore(expiresIn = 0)
    val account = account(store, MockEngine { asked.complete(Unit); answer.await(); respond(tokenJson("new", "r2"), headers = json) })
    val screen = launch { account.accessToken() }
    asked.await()
    screen.cancelAndJoin()
    answer.complete(Unit)
    withTimeout(5_000) { while (store.session!!.refreshToken != "r2") delay(10) }
    assertEquals("new", account.accessToken())
  }

  @Test fun signedOutDuringARefresh_staysSignedOut() = runBlocking {
    val asked = CompletableDeferred<Unit>()
    val answer = CompletableDeferred<Unit>()
    val store = signedInStore()
    val account = account(store, MockEngine { req ->
      if (req.url.encodedPath == "/v1/token") { asked.complete(Unit); answer.await(); respond(tokenJson("new", "r2"), headers = json) } else respond("{}", headers = json)
    })
    val refresh = async { account.refreshAfterRejected("old") }
    asked.await()
    account.signOut()
    answer.complete(Unit)
    assertNull(refresh.await())
    assertNull(store.session)
  }

  @Test fun invalidGrant_signsOut_andTheCallFails() = runBlocking {
    val store = signedInStore()
    val servers = Servers(
      auth = { respond("""{"error":"invalid_grant","message":"Session revoked"}""", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.ContentType, "application/json")) },
      validToken = { "never" },
    )
    val engine = engine(servers)
    val account = account(store, engine)
    try {
      CocoHttp.client("https://app.test", engine, account).get("api/thing")
      fail()
    } catch (e: ApiException) {
      assertEquals(401, e.status)
    }
    assertNull(store.session)
    val state = account.state.value
    assertTrue(state is AccountState.SignedOut)
    assertEquals("You were signed out. Sign in again.", (state as AccountState.SignedOut).ended?.reason)
    // Also after a restart: whose data the phone still holds.
    assertEquals(state, account(store, engine(servers)).state.value)
    // Signed out: later calls go out without a token instead of refreshing again.
    assertNull(account.accessToken())
  }

  @Test fun aTokenAboutToExpire_isRefreshedBeforeTheCall() = runBlocking {
    var refreshes = 0
    val servers = Servers(auth = { refreshes++; respond(tokenJson("new", "r2"), headers = headersOf(HttpHeaders.ContentType, "application/json")) }, validToken = { "new" })
    val engine = engine(servers)
    val account = account(signedInStore(expiresIn = 30_000), engine) // inside the 60 s margin
    CocoHttp.client("https://app.test", engine, account).get("api/thing")
    assertEquals(1, refreshes)
    assertEquals(listOf("Bearer new"), servers.productAuth.toList())
  }

  @Test fun offlineRefresh_fallsBackToTheStillValidToken() = runBlocking {
    val servers = Servers(auth = { throw java.io.IOException("offline") }, validToken = { "old" })
    val engine = engine(servers)
    val account = account(signedInStore(expiresIn = 30_000), engine)
    assertEquals("old", account.accessToken())
    assertTrue(account.isSignedIn)
  }

  // ---------- Sign-out ----------

  @Test fun aCodeForAnotherApp_isAskedWithTheRefreshToken_andKeepsTheSession() = runBlocking {
    val store = newStore()
    val engine = MockEngine { req ->
      if (req.url.encodedPath == "/v1/login") return@MockEngine respond(tokenJson("a1", "r1"), headers = json)
      assertEquals("/v1/app-codes", req.url.encodedPath)
      assertNull(req.headers[HttpHeaders.Authorization])
      assertEquals("""{"refreshToken":"r1","app":"pills"}""", String(req.body.toByteArray()))
      respond("""{"code":"hop_1","expiresIn":60}""", HttpStatusCode.Created, json)
    }
    val account = account(store, engine)
    account.signIn("ann", "pw")
    assertEquals("hop_1", account.codeFor("pills"))
    assertEquals("r1", store.session!!.refreshToken)
  }

  @Test fun signOut_endsTheSessionOnTheServer_thenWipes() = runBlocking {
    val store = signedInStore()
    val calls = mutableListOf<String>()
    val engine = MockEngine { req ->
      calls += req.method.value + " " + req.url.encodedPath + " " + req.headers[HttpHeaders.Authorization]
      respond("", HttpStatusCode.NoContent)
    }
    val account = account(store, engine)
    account.signOut()
    assertEquals(listOf("POST /v1/logout Bearer old"), calls)
    assertNull(store.session)
    assertEquals(AccountState.SignedOut(null), account.state.value)
  }

  @Test fun signOut_wipesEvenWhenTheServerFails() = runBlocking {
    val store = signedInStore()
    val engine = MockEngine { respond("""{"error":"internal"}""", HttpStatusCode.InternalServerError, json) }
    val account = account(store, engine)
    account.signOut()
    assertNull(store.session)
    assertTrue(account.state.value is AccountState.SignedOut)
  }

  // ---------- Server URLs ----------

  @Test fun serverUrls_areValidated() {
    val account = account(newStore(), MockEngine { respond("") })
    account.servers = ServerUrls("https://auth.example.com/", "https://mail.example.com")
    assertEquals(ServerUrls("https://auth.example.com", "https://mail.example.com"), account.servers)
    try {
      account.servers = ServerUrls("http://auth.example.com", "https://mail.example.com")
      fail()
    } catch (e: IllegalArgumentException) {
      assertEquals("The URL must start with https://", e.message)
    }
    assertEquals("https://auth.example.com", account.servers.authUrl)
  }
}

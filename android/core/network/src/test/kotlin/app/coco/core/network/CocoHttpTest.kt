package app.coco.core.network

import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CocoHttpTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")

  @Serializable private data class Thing(val id: Int, val name: String? = null, val tags: List<String> = emptyList())

  private class Tokens(var token: String?, val fresh: String?) : BearerTokenProvider {
    var refreshed = 0
    override suspend fun accessToken() = token
    override suspend fun refreshAfterRejected(rejected: String): String? { refreshed++; token = fresh; return fresh }
  }

  @Test fun apiException_parsesErrorCodeMessageAndDetails() {
    val e = ApiException.from(429, """{"error":"rate_limited","message":"Slow down","retryAfter":30}""")
    assertEquals(429, e.status); assertEquals("rate_limited", e.code); assertEquals("Slow down", e.message)
    assertEquals("30", e.details!!["retryAfter"]!!.jsonPrimitive.content)
    // Endpoints that send only a sentence in "error".
    assertEquals("wrong username or password", ApiException.from(401, """{"error":"wrong username or password"}""").message)
    val bare = ApiException.from(502, "<html>Bad gateway</html>")
    assertNull(bare.code); assertEquals("HTTP 502", bare.message)
    assertTrue(ApiException.from(401, "").isUnauthorized); assertTrue(ApiException.from(403, "").isForbidden)
    assertFalse((ApiException(500, null, "x") as Throwable) is java.io.IOException) // "refused" must not look like "offline"
  }

  @Test fun json_ignoresUnknownKeys_coercesNulls_andOmitsUnsetFields() = runTest {
    val engine = MockEngine { req ->
      assertEquals("""{"id":1,"tags":[]}""", String(req.body.toByteArray()))
      respond("""{"id":2,"name":null,"tags":null,"future":true}""", headers = json)
    }
    val client = CocoHttp.client("https://x.test", engine)
    val t: Thing = client.post("things") { setBody(Thing(1)) }.body()
    assertEquals(Thing(2, null, emptyList()), t)
  }

  @Test fun relativePathsJoinTheBaseUrl_whichIsReadPerRequest() = runTest {
    var base = "https://a.test/api/"
    val urls = mutableListOf<String>()
    val engine = MockEngine { req -> urls += req.url.toString(); respond("{}", headers = json) }
    val client = CocoHttp.client({ base }, engine)
    client.get("v1/me")
    base = "https://b.test/api"
    client.get("v1/me")
    assertEquals(listOf("https://a.test/api/v1/me", "https://b.test/api/v1/me"), urls)
  }

  @Test fun bearerIsAdded_401RefreshesOnceAndRetries() = runTest {
    val auths = mutableListOf<String?>()
    val engine = MockEngine { req ->
      auths += req.headers[HttpHeaders.Authorization]
      if (req.headers[HttpHeaders.Authorization] == "Bearer a") respond("{}", HttpStatusCode.Unauthorized, json) else respond("{}", headers = json)
    }
    val tokens = Tokens("a", "b")
    CocoHttp.client("https://x.test", engine, tokens).get("me")
    assertEquals(listOf("Bearer a", "Bearer b"), auths)
    assertEquals(1, tokens.refreshed)
  }

  @Test fun noFreshToken_meansThe401IsThrown_andNoRetry() = runTest {
    var calls = 0
    val engine = MockEngine { calls++; respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized, json) }
    try {
      CocoHttp.client("https://x.test", engine, Tokens("a", null)).get("me")
      fail()
    } catch (e: ApiException) {
      assertEquals(401, e.status)
    }
    assertEquals(1, calls)
  }

  @Test fun skipAuth_sendsNoToken_andDoesNotRefresh() = runTest {
    val engine = MockEngine { req ->
      assertNull(req.headers[HttpHeaders.Authorization])
      respond("""{"error":"invalid_credentials"}""", HttpStatusCode.Unauthorized, json)
    }
    val tokens = Tokens("a", "b")
    try {
      CocoHttp.client("https://x.test", engine, tokens).post("v1/login") { attributes.put(SkipAuth, true) }
      fail()
    } catch (e: ApiException) {
      assertEquals("invalid_credentials", e.code)
    }
    assertEquals(0, tokens.refreshed)
  }

  @Test fun pathSegment_encodesEverythingReserved() = runTest {
    assertEquals("a%2Fb%2Bc%3D%20d", pathSegment("a/b+c= d"))
    assertEquals("%3C1%40x%3E", pathSegment("<1@x>"))
    val engine = MockEngine { req ->
      assertEquals("/api/messages/1/a%2Fb%2Bc%3D%20d", req.url.encodedPath)
      respond("{}", headers = json)
    }
    CocoHttp.client("https://x.test/api", engine).get("messages/1/${pathSegment("a/b+c= d")}")
  }

  @Test fun reconnectBackoff_doublesUpTo30s() {
    assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::reconnectDelay))
    assertEquals("wss://m.test/ws", webSocketUrl("https://m.test/ws"))
    assertEquals("ws://10.0.2.2:8787/ws", webSocketUrl("http://10.0.2.2:8787/ws"))
  }

  @Test fun theToken_goesToTheClientsOwnServerOnly() = runTest {
    val sent = mutableListOf<String?>()
    val engine = MockEngine { req -> sent += req.headers[HttpHeaders.Authorization]; respond("{}", headers = json) }
    val client = CocoHttp.client("https://x.test/api", engine, Tokens("t", null))
    client.get("things")
    client.get("https://elsewhere.test/things")
    client.get("http://x.test/things")
    assertEquals(listOf("Bearer t", null, null), sent)
  }

  @Test fun redirects_areNotFollowed() = runTest {
    var requests = 0
    val engine = MockEngine { requests++; respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "https://elsewhere.test/")) }
    try {
      CocoHttp.client("https://x.test", engine).post("token") { setBody("secret") }
      fail()
    } catch (e: ApiException) {
      assertEquals(307, e.status)
    }
    assertEquals(1, requests)
  }
}

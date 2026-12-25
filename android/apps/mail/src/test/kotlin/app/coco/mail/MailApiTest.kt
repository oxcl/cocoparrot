package app.coco.mail

import app.coco.core.network.ApiException
import app.coco.core.network.BearerTokenProvider
import app.coco.core.push.PushRegistrar
import app.coco.core.push.PushRegistration
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The mail API client: every call carries the Coco Auth bearer token. */
class MailApiTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")

  private class FakeAuth(var token: String? = "acc1", val fresh: String? = null) : BearerTokenProvider {
    var refreshes = 0
    override suspend fun accessToken() = token
    override suspend fun refreshAfterRejected(rejected: String): String? { refreshes++; token = fresh; return fresh }
  }

  @Test fun everyCallSendsTheBearerToken_noCookie() = runTest {
    val engine = MockEngine { req ->
      assertEquals("Bearer acc1", req.headers[HttpHeaders.Authorization])
      assertNull(req.headers[HttpHeaders.Cookie])
      assertEquals("/api/me", req.url.encodedPath)
      respond("""{"owner":"u","kind":"owner","name":"u","scopes":["read"],"perspective":"human"}""", headers = json)
    }
    val me = MailApi("https://mail.test", FakeAuth(), engine).me()
    assertEquals("owner", me.kind); assertTrue("read" in me.scopes)
  }

  @Test fun rejectedToken_isRefreshedOnceAndTheCallRetried() = runTest {
    val seen = mutableListOf<String?>()
    val engine = MockEngine { req ->
      seen += req.headers[HttpHeaders.Authorization]
      if (req.headers[HttpHeaders.Authorization] == "Bearer old") respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized, json)
      else respond("""[{"id":1,"email":"a@b.c"}]""", headers = json)
    }
    val auth = FakeAuth("old", fresh = "new")
    assertEquals("a@b.c", MailApi("https://mail.test", auth, engine).accounts()[0].email)
    assertEquals(listOf("Bearer old", "Bearer new"), seen)
    assertEquals(1, auth.refreshes)
  }

  @Test fun signedOutDuringRefresh_surfaces401() = runTest {
    val engine = MockEngine { respond("""{"error":"unauthorized","message":"Session expired"}""", HttpStatusCode.Unauthorized, json) }
    try {
      MailApi("https://mail.test", FakeAuth("old", fresh = null), engine).accounts()
      fail("expected ApiException")
    } catch (e: ApiException) {
      assertTrue(e.isUnauthorized); assertEquals("Session expired", e.message)
    }
  }

  @Test fun serverErrorMessageIsKept() = runTest {
    val engine = MockEngine { respond("""{"error":"owner only"}""", HttpStatusCode.Forbidden, json) }
    try {
      MailApi("https://mail.test", FakeAuth(), engine).removeAccount(3)
      fail("expected ApiException")
    } catch (e: ApiException) {
      assertEquals(403, e.status); assertEquals("owner only", e.message)
    }
  }

  @Test fun idsAreEncodedAsOneSegment_andQueryParamsSkipNulls() = runTest {
    val seen = mutableListOf<String>()
    val engine = MockEngine { req ->
      seen += req.method.value + " " + req.url.encodedPath + (req.url.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "") + " " + String(req.body.toByteArray())
      respond("""{"items":[],"hasMore":false}""", headers = json)
    }
    val api = MailApi("https://mail.test/", FakeAuth(), engine)
    api.setSeen(2, "abc/+= d", true)
    api.inbox("inbox")
    api.modify(2, "x", add = listOf("STARRED"))
    assertEquals("POST /api/messages/2/abc%2F%2B%3D%20d/seen {\"seen\":true}", seen[0])
    assertEquals("GET /api/inbox?view=inbox&limit=30 ", seen[1])
    assertEquals("POST /api/messages/2/x/modify {\"add\":[\"STARRED\"],\"remove\":[]}", seen[2])
  }

  @Test fun notificationsAreSetUpAndCheckedForThisSession() = runTest {
    val seen = mutableListOf<String>()
    val engine = MockEngine { req ->
      seen += req.method.value + " " + req.url.encodedPath + (req.url.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "") + " " + String(req.body.toByteArray())
      if (req.method == HttpMethod.Put) respond("""{"ok":true,"pushTransports":["socket","fcm"]}""", headers = json)
      else respond("""{"now":7,"items":[{"kind":"item","app":"mail","id":"1:a","thread":"1:t"}]}""", headers = json)
    }
    val api = MailApi("https://mail.test", FakeAuth(), engine)
    assertEquals(listOf("socket", "fcm"), api.setPush(PushRegistration("fcm", "f1")))
    api.setPush(PushRegistration("socket"))
    assertEquals(NewMail(7, listOf(mapOf("kind" to "item", "app" to "mail", "id" to "1:a", "thread" to "1:t"))), api.newMail(null))
    api.newMail(7)
    assertEquals(
      listOf(
        "PUT /api/device/push {\"transport\":\"fcm\",\"token\":\"f1\"}",
        "PUT /api/device/push {\"transport\":\"socket\"}",
        "GET /api/device/new ",
        "GET /api/device/new?since=7 ",
      ),
      seen,
    )
  }

  @Test fun aTransportTheServerCannotDeliver_saysWhichItCan() = runTest {
    val engine = MockEngine { respond("""{"error":"push_unsupported","message":"No Firebase here","pushTransports":["socket"]}""", HttpStatusCode.Conflict, json) }
    try {
      MailApi("https://mail.test", FakeAuth(), engine).setPush(PushRegistration("fcm", "f1"))
      fail("expected ApiException")
    } catch (e: ApiException) {
      assertEquals(listOf("socket"), PushRegistrar.unsupported(e))
    }
  }

  @Test fun attachmentsComeBackAsBytes() = runTest {
    val engine = MockEngine { respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "application/octet-stream")) }
    assertArrayEquals(byteArrayOf(1, 2, 3), MailApi("https://mail.test", FakeAuth(), engine).attachment(1, "m", "a"))
  }

  @Test fun changingTheServerUrlAppliesToTheNextCall() = runTest {
    var base = "https://one.test"
    val hosts = mutableListOf<String>()
    val engine = MockEngine { req -> hosts += req.url.host; respond("[]", headers = json) }
    val api = MailApi({ base }, FakeAuth(), engine)
    api.accounts(); base = "https://two.test"; api.accounts()
    assertEquals(listOf("one.test", "two.test"), hosts)
  }
}

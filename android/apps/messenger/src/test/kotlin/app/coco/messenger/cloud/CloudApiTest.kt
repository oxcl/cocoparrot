package app.coco.messenger.cloud

import app.coco.core.network.ApiException
import app.coco.core.network.BearerTokenProvider
import app.coco.core.push.PushRegistration
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Coco Auth session stand-in: hands out [token]; after a 401, [fresh] (or nothing = signed out). */
private class FakeAuth(var token: String? = "tok", val fresh: String? = null) : BearerTokenProvider {
  var refreshes = 0
  override suspend fun accessToken() = token
  override suspend fun refreshAfterRejected(rejected: String): String? {
    refreshes++
    token = fresh
    return fresh
  }
}

class CloudApiTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")

  @Test
  fun register_sendsBearerNameInstallationIdAndHowToReachIt_noPassword() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Post, req.method)
      assertEquals("https://api.test/api/device/register", req.url.toString())
      assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
      val body = String(req.body.toByteArray())
      assertEquals("""{"name":"Pixel 9","installationId":"3f2a9c01b7d45e68","push":{"transport":"fcm","token":"f1"}}""", body)
      respond("""{"deviceId":"d1","user":{"id":7,"username":"admin","kind":"owner"},"pushTransports":["socket","fcm"]}""", headers = json)
    }
    val res = CloudApi("https://api.test/", FakeAuth(), engine).register("Pixel 9", "3f2a9c01b7d45e68", PushRegistration("fcm", "f1"))
    assertEquals("d1", res.deviceId)
    assertEquals("admin", res.user!!.username)
    assertEquals(listOf("socket", "fcm"), res.pushTransports)
  }

  @Test
  fun register_withoutPush_leavesItOut_butAlwaysSendsTheInstallationId() = runTest {
    val engine = MockEngine { req ->
      assertEquals("""{"name":"Pixel","installationId":"0123456789abcdef"}""", String(req.body.toByteArray()))
      respond("""{"deviceId":"d1","pushTransports":["socket"]}""", headers = json)
    }
    assertEquals("d1", CloudApi("https://api.test", FakeAuth(), engine).register("Pixel", "0123456789abcdef", null).deviceId)
  }

  @Test
  fun setPush_putsTheTransport_andHearsWhatTheServerCanDo() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Put, req.method)
      assertEquals("/api/device/push", req.url.encodedPath)
      assertEquals("""{"transport":"socket"}""", String(req.body.toByteArray()))
      respond("""{"pushTransports":["socket"]}""", headers = json)
    }
    assertEquals(listOf("socket"), CloudApi("https://api.test", FakeAuth(), engine).setPush(PushRegistration("socket")))
  }

  @Test
  fun expiredToken_isRefreshedOnceAndRetried() = runTest {
    val seen = mutableListOf<String?>()
    val engine = MockEngine { req ->
      seen += req.headers[HttpHeaders.Authorization]
      if (req.headers[HttpHeaders.Authorization] == "Bearer old") respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized, json)
      else respond("""{"items":[]}""", headers = json)
    }
    val auth = FakeAuth("old", fresh = "new")
    assertEquals(emptyList<OutboxItem>(), CloudApi("https://api.test", auth, engine).claimOutbox())
    assertEquals(listOf("Bearer old", "Bearer new"), seen)
    assertEquals(1, auth.refreshes)
  }

  @Test
  fun errors_areApiExceptionsWithServerCode() = runTest {
    val engine = MockEngine { respond("""{"error":"forbidden","message":"No send permission on this line"}""", HttpStatusCode.Forbidden, json) }
    val e = assertThrows(ApiException::class.java) {
      kotlinx.coroutines.runBlocking { CloudApi("https://api.test", FakeAuth(), engine).send(1, "+1555", "hi") }
    }
    assertEquals(403, e.status)
    assertEquals("forbidden", e.code)
    assertEquals("No send permission on this line", e.message)
    assertTrue(e.isForbidden)
  }

  @Test
  fun removeDevice_deletesEncodedId() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Delete, req.method)
      assertEquals("/api/v1/devices/a%2Fb%20c", req.url.encodedPath)
      respond("", HttpStatusCode.NoContent)
    }
    CloudApi("https://api.test", FakeAuth(), engine).removeDevice("a/b c")
  }

  @Test
  fun uploadAndOutbox_sendBearerToken() = runTest {
    val engine = MockEngine { req ->
      assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
      when (req.url.encodedPath) {
        "/api/device/messages" -> {
          assertEquals(HttpMethod.Post, req.method)
          assertTrue(String(req.body.toByteArray()).contains("\"localId\":5"))
          respond("""{"accepted":1,"rejected":0}""", headers = json)
        }
        "/api/device/outbox" -> respond("""{"items":[{"id":"o1","address":"+1555","body":"hi","lineId":3,"subId":2,"createdAt":1}]}""", headers = json)
        else -> error("unexpected ${req.url}")
      }
    }
    val api = CloudApi("https://api.test", FakeAuth(), engine)
    api.uploadMessages(listOf(UploadMessage(5, 1, 2, "+1555", null, "yo", 1, 1000, false)))
    assertEquals(listOf(OutboxItem("o1", "+1555", "hi", lineId = 3, subId = 2)), api.claimOutbox())
  }

  @Test
  fun v1_stateOmitsUnsetFields_andEncodesConversationKey() = runTest {
    val seen = mutableListOf<String>()
    val engine = MockEngine { req ->
      seen += req.method.value + " " + req.url.encodedPath + " " + String(req.body.toByteArray())
      respond("""{"ok":true,"id":"x","status":"pending","lineId":4,"conversation":"4:5551234567"}""", headers = json)
    }
    val api = CloudApi("https://api.test", FakeAuth(), engine)
    api.setState(3, "my bank", StateRequest(read = true))
    api.send(4, "+1 555 123 4567", "hello")
    assertEquals("POST /api/v1/conversations/3/my%20bank/state {\"read\":true}", seen[0])
    assertTrue(seen[1], seen[1].startsWith("POST /api/v1/send {\"line\":4,"))
  }

  @Test
  fun v1_parsesViews() = runTest {
    val engine = MockEngine {
      respond(
        """{"groups":[{"id":"mailbox","name":"","views":[{"id":"inbox","name":"Inbox","icon":"inbox","unread":3}]},
          {"id":"lines","name":"Phone lines","views":[{"id":"line:1","name":"SIM 1","icon":"sim","unread":0,"enabled":false,
          "line":{"id":1,"deviceName":"Pixel","number":null,"online":false,"lastSeenAt":5,"canSend":true}}]}]}""",
        headers = json,
      )
    }
    val v = CloudApi("https://api.test", FakeAuth(), engine).views()
    assertEquals(3, v.groups[0].views[0].unread)
    assertEquals(false, v.groups[1].views[0].line!!.online)
  }
}

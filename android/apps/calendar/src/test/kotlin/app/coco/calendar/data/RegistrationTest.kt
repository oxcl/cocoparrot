package app.coco.calendar.data

import android.app.Application
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.BearerTokenProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The server knows when the next alarm is due, so that it can wake a phone that dropped it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RegistrationTest {
  private object Token : BearerTokenProvider {
    override suspend fun accessToken() = "tok"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }

  private val sent = mutableListOf<String>()
  private var signedIn = true
  private val engine = MockEngine { req ->
    sent += "${req.method.value} ${req.url.encodedPath}" + if (req.url.encodedPath.endsWith("/wake")) " " + String(req.body.toByteArray()) else ""
    if (req.url.encodedPath.endsWith("/devices")) respond("""{"deviceId":"d1"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    else respond("", HttpStatusCode.NoContent)
  }
  private val api = CalendarApi({ "https://calendar.example" }, Token, engine)
  private val registration = Registration({ api }, MemoryKeyValueStore(), { "phone-1" }, { "token" }, { signedIn })
  private fun run(block: suspend Registration.() -> Unit) = runBlocking { registration.block() }

  @Test fun theNextAlarmIsToldOnceThePhoneIsKnown() {
    assertTrue(registration.wakeChanged(5_000))
    run { sendWake() }
    assertEquals("not registered yet", emptyList<String>(), sent)
    run { register(); sendWake(); sendWake() }
    assertEquals(listOf("POST /api/v1/devices", """PUT /api/v1/wake {"at":5000}"""), sent)
    assertFalse(registration.wakeChanged(5_000))
    assertTrue(registration.wakeChanged(null))
    run { sendWake() }
    assertEquals("""PUT /api/v1/wake {"at":null}""", sent.last())
  }

  @Test fun signingOutStartsOver() {
    registration.wakeChanged(5_000)
    run { register(); sendWake(); signOut { signedIn = false } }
    assertEquals("DELETE /api/v1/devices/d1", sent.last())
    assertFalse("nobody to tell it for", registration.wakeChanged(6_000))
    signedIn = true
    run { register(); sendWake() }
    assertEquals("""PUT /api/v1/wake {"at":6000}""", sent.last())
  }
}

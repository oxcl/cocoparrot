package app.coco.calendar.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.items.CocoItem
import app.coco.core.network.BearerTokenProvider
import app.coco.core.push.CocoPush
import app.coco.core.push.PushHandler
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushStatus
import app.coco.core.push.PushTransport
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RegistrationTest {
  private class Way(override val id: String) : PushTransport {
    override val title = id
    override val summary = ""
    override val rank = if (id == "fcm") 2 else 1
    override val status = MutableStateFlow(PushStatus("on"))
    override suspend fun registration(context: Context) = PushRegistration(id, "token".takeIf { id == "fcm" })
    override fun start(context: Context) = Unit
    override fun stop(context: Context) = Unit
  }

  private object Token : BearerTokenProvider {
    override suspend fun accessToken() = "tok"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }

  private object Handler : PushHandler {
    override fun onItem(context: Context, item: CocoItem) = Unit
    override fun onRegistrationChanged(context: Context) = Unit
  }

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private val sent = mutableListOf<String>()
  private var serverHas = listOf("fcm", "socket")
  private var knowsThePhone = true
  private var signedIn = true

  private val engine = MockEngine { req ->
    val call = "${req.method.value} ${req.url.encodedPath}"
    val body = String(req.body.toByteArray())
    sent += if (body.isEmpty()) call else "$call $body"
    val asked = Regex(""""transport":"(\w+)"""").find(body)?.groupValues?.get(1)
    val can = serverHas.joinToString(",") { "\"$it\"" }
    when {
      asked != null && asked !in serverHas -> respond("""{"error":"push_unsupported","pushTransports":[$can]}""", HttpStatusCode.Conflict, json)
      req.url.encodedPath == "/api/v1/devices" -> {
        knowsThePhone = true
        respond("""{"deviceId":"d1","pushTransports":[$can]}""", headers = json)
      }
      req.url.encodedPath == "/api/v1/push" ->
        if (knowsThePhone) respond("""{"pushTransports":[$can]}""", headers = json)
        else respond("""{"error":"Register this phone first"}""", HttpStatusCode.Forbidden, json)
      else -> respond("", HttpStatusCode.NoContent)
    }
  }
  private val api = CalendarApi({ "https://p.test" }, Token, engine)
  private val registration = Registration(context, { api }, MemoryKeyValueStore(), { "0123456789abcdef" }, { signedIn })

  @Before fun push() =
    CocoPush.init(context, Handler, own = listOf(Way("fcm"), Way("socket")), kv = MemoryKeyValueStore(), found = emptyList())

  @Test fun registersThePhone_withTheChosenWay() = runTest {
    CocoPush.choose(context, "fcm")
    registration.register()
    assertTrue(sent.single(), sent.single().startsWith("POST /api/v1/devices {"))
    assertTrue(sent.single(), sent.single().endsWith(""""push":{"transport":"fcm","token":"token"}}"""))
    assertEquals(listOf("fcm", "socket"), CocoPush.registrar.server.value.can)
    assertEquals("fcm", CocoPush.registrar.server.value.has?.transport)
  }

  @Test fun aWayTheServerLacks_leavesThePhoneRegisteredWithoutOne() = runTest {
    serverHas = listOf("socket")
    CocoPush.choose(context, "fcm")
    registration.register()
    assertEquals(2, sent.size)
    assertFalse(sent.last(), "\"push\"" in sent.last())
    assertEquals(listOf("socket"), CocoPush.registrar.server.value.can)
    assertNull(CocoPush.registrar.server.value.has)
  }

  @Test fun aChangedChoice_isSentAlone_andAnUnknownPhoneRegistersAgain() = runTest {
    CocoPush.choose(context, "fcm")
    registration.register()
    CocoPush.choose(context, "socket")
    registration.sendPush()
    assertEquals("""PUT /api/v1/push {"transport":"socket"}""", sent.last())
    knowsThePhone = false
    registration.sendPush()
    assertTrue(sent.last(), sent.last().startsWith("POST /api/v1/devices {"))
  }

  // Real time: the sign-out gives the server a few seconds to answer.
  @Test fun signingOut_removesThePhone_andNothingRegistersItMeanwhile() = runBlocking {
    CocoPush.choose(context, "socket")
    registration.register()
    sent.clear()
    val meanwhile = mutableListOf<Job>()
    registration.signOut {
      // A sync or a push change that comes while signing out waits, and then finds nobody signed in.
      meanwhile += launch { registration.register() }
      meanwhile += launch { registration.sendPush() }
      delay(100)
      signedIn = false
    }
    meanwhile.joinAll()
    assertEquals(listOf("DELETE /api/v1/devices/d1"), sent)
    assertNull(CocoPush.registrar.server.value.has)
  }

  /** The server knows when the next alarm is due, so that it can wake a phone that dropped it. */
  @Test fun theNextAlarmIsToldOnceThePhoneIsKnown() = runTest {
    CocoPush.choose(context, "socket")
    assertTrue(registration.wakeChanged(5_000))
    registration.sendWake()
    assertEquals("not registered yet", emptyList<String>(), sent)
    registration.register()
    registration.sendWake()
    registration.sendWake()
    assertEquals(listOf("""PUT /api/v1/wake {"at":5000}"""), sent.drop(1))
    assertFalse(registration.wakeChanged(5_000))
    assertTrue(registration.wakeChanged(null))
    registration.sendWake()
    assertEquals("""PUT /api/v1/wake {"at":null}""", sent.last())
  }

  @Test fun afterSigningOutTheNextAlarmIsToldAgain() = runBlocking {
    CocoPush.choose(context, "socket")
    registration.wakeChanged(5_000)
    registration.register()
    registration.sendWake()
    registration.signOut { signedIn = false }
    assertFalse("nobody to tell it for", registration.wakeChanged(6_000))
    signedIn = true
    registration.register()
    registration.sendWake()
    assertEquals("""PUT /api/v1/wake {"at":6000}""", sent.last())
  }
}

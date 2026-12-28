package app.coco.cloud

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.push.UnifiedPush
import app.coco.cloud.data.AppMessenger
import app.coco.cloud.data.PushApi
import app.coco.cloud.data.ReceivedApp
import app.coco.cloud.data.ReceivedApps
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReceivedAppsTest {
  private var signedIn = true
  private var online = true
  private var made = 0
  private var repairs = 0
  private val onServer = mutableListOf<String>()
  private val installed = mutableSetOf("mail", "pills")
  private val said = mutableListOf<String>()
  private val kv = MemoryKeyValueStore()

  private val server = MockEngine { req ->
    if (!online) throw IOException("offline")
    val json = headersOf(HttpHeaders.ContentType, "application/json")
    if (req.method == HttpMethod.Post) {
      val id = "a${++made}"
      onServer += id
      respond("""{"id":"$id"}""", HttpStatusCode.Created, json)
    } else {
      onServer -= req.url.encodedPath.substringAfterLast('/')
      respond("""{"ok":true}""", headers = json)
    }
  }
  private val api = PushApi({ "https://push.example.org/" }, null, server)

  private val apps = open()
  private fun open() = ReceivedApps(kv, { api }, { "https://push.example.org/" }, { signedIn }, object : AppMessenger {
    override fun isInstalled(packageName: String) = packageName in installed
    override fun endpoint(app: ReceivedApp, url: String) { said += "${app.packageName} ${app.token} $url" }
    override fun failed(packageName: String, token: String, reason: String) { said += "$packageName $token $reason" }
    override fun unregistered(app: ReceivedApp) { said += "${app.packageName} ${app.token} gone" }
    override fun message(app: ReceivedApp, bytes: ByteArray) { said += "${app.packageName} ${app.token} \"${bytes.decodeToString()}\"" }
  }, repair = { repairs++ })

  private fun saidNow() = said.toList().also { said.clear() }

  @Test fun anApp_getsAnAddress_theSameEachTime_andItsMessages() = runBlocking {
    apps.register("mail", "t1")
    apps.register("mail", "t1")
    assertEquals(List(2) { "mail t1 https://push.example.org/p/a1" }, saidNow())
    // Kept across a restart.
    assertTrue(open().message("a1", "hi".encodeToByteArray()))
    assertEquals(listOf("mail t1 \"hi\""), saidNow())
    assertFalse(apps.message("other", ByteArray(0)))
  }

  @Test fun anotherApp_cantTakeOrEndATokenThatIsntItsOwn() = runBlocking {
    apps.register("mail", "t1")
    saidNow()
    apps.register("pills", "t1")
    apps.unregister("pills", "t1")
    assertEquals(listOf("pills t1 ${UnifiedPush.INTERNAL_ERROR}"), saidNow())
    assertEquals(listOf("a1"), onServer)
    apps.unregister("mail", "t1")
    assertEquals(listOf("mail t1 gone"), saidNow())
    assertTrue(onServer.isEmpty())
  }

  @Test fun whoAskedBeforeItWasSetUp_hearsWhenItIs() = runBlocking {
    signedIn = false
    apps.register("mail", "t1")
    apps.register("mail", "t2") // an app that was refused asks with a new one
    assertEquals(listOf("mail t1 ACTION_REQUIRED", "mail t2 ACTION_REQUIRED"), saidNow())
    signedIn = true
    online = false
    apps.register("pills", "t3")
    assertEquals(listOf("pills t3 NETWORK"), saidNow())
    assertEquals(1, repairs)
    online = true
    apps.reconcile(emptyList())
    assertEquals(listOf("mail t2 https://push.example.org/p/a1", "pills t3 https://push.example.org/p/a2"), saidNow())
  }

  @Test fun aNewSignIn_givesEveryoneANewAddress_andWhatNobodyHasGoesBack() = runBlocking {
    apps.register("mail", "t1")
    apps.register("pills", "t2")
    apps.signedOut()
    onServer += "left"
    saidNow()
    installed -= "pills"
    apps.reconcile(listOf("left"))
    assertEquals(listOf("mail t1 https://push.example.org/p/a3"), saidNow())
    assertEquals(listOf("mail"), apps.apps.value.map { it.packageName })
    assertFalse("left" in onServer)
  }

  @Test fun anAppThatWasRemoved_isForgottenAtItsNextMessage() = runBlocking {
    apps.register("mail", "t1")
    saidNow()
    installed.clear()
    assertTrue(apps.message("a1", ByteArray(1)))
    assertTrue(saidNow().isEmpty() && apps.apps.value.isEmpty() && onServer.isEmpty())
  }
}

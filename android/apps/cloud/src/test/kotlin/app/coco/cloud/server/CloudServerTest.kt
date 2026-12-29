package app.coco.cloud.server

import app.coco.core.auth.CocoAccount
import app.coco.core.auth.SealedStore
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.TokenCipher
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.common.MemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudServerTest {
  private object Open : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private val cloudflare = FakeCloudflare()
  private var version = 2L
  private var birthday = false
  private var chosen = ""
  private var chatGptAfter = 0
  private var live = true
  private val told = mutableListOf<String>()
  private var isFromBefore = false

  /** Cloudflare, and the server that runs there. */
  private val engine = MockEngine { req ->
    if (req.url.host == "api.cloudflare.com") {
      if (req.url.encodedPath.endsWith("/scripts/coco")) version = 3
      return@MockEngine cloudflare.answer(this, req)
    }
    val path = req.url.encodedPath
    val body = req.body.toByteArray().decodeToString()
    val signedIn = req.headers[HttpHeaders.Authorization] == "Bearer a"
    if (req.method == HttpMethod.Put) told += "$path $body"
    fun json(text: String, status: HttpStatusCode = HttpStatusCode.OK) = respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
    when {
      path.endsWith("/v1/token") -> json("""{"accessToken":"a","refreshToken":"r","expiresIn":900,"session":{"id":"s1"}}""")
      path.endsWith("/v1/me") -> json("""{"user":{"id":1,"username":"owner","kind":"owner","apps":["birthday"]}}""")
      path.endsWith("/v1/app-codes") -> json("""{"code":"once"}""")
      isFromBefore -> json("""{"error":"not_found"}""", HttpStatusCode.NotFound)
      path.endsWith("/info") && !signedIn -> json("""{"server":$version,"oldest":{}}""")
      path.endsWith("/info") -> json(
        """{"server":$version,"oldest":{},"cloud":"https://coco.me.example/cloud","apps":{"birthday":{"on":$birthday,"address":"https://coco.me.example/birthday"}},
          "ai":{"text":true,"voice":true,"search":false,"decide":true},"files":{"jobs":false}}""",
      )
      !signedIn -> json("{}", HttpStatusCode.Unauthorized)
      path == "/cloud/api/v1/apps/birthday" -> json("{}").also { birthday = "true" in body }
      path == "/cloud/api/v1/ai" -> json("""{"text":{"who":"$chosen","url":"","model":"","hasKey":false}}""")
      path == "/cloud/api/v1/ai/text" && "chatgpt" in body && chatGptAfter-- > 0 -> json("""{"error":"conflict","message":"ChatGPT isn't signed in"}""", HttpStatusCode.Conflict)
      path == "/cloud/api/v1/ai/text" -> json("{}").also { chosen = Regex(""""who":"(\w+)"""").find(body)!!.groupValues[1] }
      path == "/cloud/api/v1/ai/live/access" -> if (live) json("""{"access":"after $body","account":"acc","until":null}""") else json("""{"error":"It is off."}""", HttpStatusCode.Conflict)
      else -> json("{}", HttpStatusCode.NotFound)
    }
  }

  private val kv = MemoryKeyValueStore()
  private val account = CocoAccount(SecureTokenStore(MemoryKeyValueStore(), Open), "cloud", "Pixel", engine = engine, place = "push")
  private val login = object : CloudflareAccess {
    override var account: CloudflareAccount? = CloudflareAccount("acc", "Mine")
    override suspend fun token() = "token"
  }
  private var newest = 2L
  private val releases = object : ServerReleases {
    override suspend fun newest() = this@CloudServerTest.newest
    override suspend fun download() = MadeUpRelease.bundle(this@CloudServerTest.newest)
  }

  private fun CoroutineScope.server() = CloudServer(account, login, releases, SealedStore(kv, Open), this, engine, "Pixel")

  /** Waits for what was started (the calls run on threads of their own). */
  private suspend fun CoroutineScope.done() {
    while (coroutineContext.job.children.any()) coroutineContext.job.children.toList().joinAll()
  }

  @Test fun theFirstTime_itSetsUpTheServer_signsIn_andAsksAboutAi() = runTest {
    val server = server()
    server.start()
    done()
    assertEquals("nobody asked for one", emptyList<String>(), cloudflare.changes)
    newest = 3
    server.setUp()
    done()
    assertNull(server.state.value.error)
    assertEquals(ServerUrls("https://coco.me.workers.dev/auth", "https://coco.me.workers.dev/push"), account.servers)
    assertTrue(account.isSignedIn)
    assertTrue(server.state.value.asksAi)
    assertFalse(server.state.value.known.hasPassword)
    assertEquals(3L, server.state.value.info?.server)
  }

  @Test fun aServerThatIsThere_isSignedInToAtTheStart_butNotAfterSigningOut() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    cloudflare.hasPassword = true
    val server = server()
    server.start()
    done()
    assertEquals(ServerUrls("https://auth.me.example", "https://push.me.example"), account.servers)
    assertTrue(account.isSignedIn && server.state.value.known.hasPassword)
    assertFalse(server.state.value.asksAi)
    assertEquals(emptyList<String>(), cloudflare.changes)
    account.signOut()
    server.forget()
    server().start()
    done()
    assertFalse(account.isSignedIn)
    server().setUp()
    done()
    assertTrue(account.isSignedIn)
  }

  @Test fun aNewerVersion_isPutOnIt_unlessThePersonWantsToSayWhen() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND.replace("script", "app")
    val server = server()
    server.setUp()
    done()
    server.setUpdatesItself(false)
    newest = 3
    server.check()
    done()
    assertTrue(server.state.value.outdated)
    assertEquals("", cloudflare.upload)
    server.setUpdatesItself(true)
    server.check()
    done()
    assertTrue(""""name":"VERSION","text":"3"""" in cloudflare.upload)
    assertFalse(server.state.value.outdated)
    assertNull(server.state.value.step)
  }

  @Test fun aServerDeployedByScript_isOnlyUpdatedWhenAsked() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    val server = server()
    server.setUp()
    done()
    newest = 3
    server.check()
    done()
    assertTrue(server.state.value.outdated)
    assertEquals("", cloudflare.upload)
    server.update()
    done()
    assertTrue(""""name":"VERSION","text":"3"""" in cloudflare.upload)
  }

  /** An app that was only updated: signed in, at an address of the push part's own. */
  @Test fun whoWasSignedInBefore_staysSo_andSeesTheServersAddress() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    account.servers = ServerUrls("https://auth.me.example", "https://push.me.example")
    account.signInWithSession("before")
    val server = server()
    server.start()
    server.check()
    done()
    assertEquals("https://coco.me.example", server.state.value.known.address)
    assertEquals(ServerUrls("https://auth.me.example", "https://push.me.example"), account.servers)
    assertFalse(cloudflare.queries.any { "auth_sessions" in it })
  }

  @Test fun aServerOnAnotherAccount_isNotTouched() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    account.servers = ServerUrls("https://auth.friend.example", "https://push.friend.example")
    account.signInWithSession("theirs")
    val server = server()
    newest = 3
    server.update()
    done()
    assertTrue(server.state.value.error, "isn't on this Cloudflare account" in server.state.value.error!!)
    assertEquals(emptyList<String>(), cloudflare.changes)
  }

  @Test fun anApp_isTurnedOn_andSignedIn() = runTest {
    val server = server()
    assertNull(server.connectionFor("birthday"))
    cloudflare.bindings = FakeCloudflare.BY_HAND
    server.setUp()
    done()
    val to = server.connectionFor("birthday")!!
    assertTrue(birthday)
    assertEquals(listOf("https://auth.me.example", "https://coco.me.example/birthday", "once"), listOf(to.authUrl, to.serverUrl, to.code))
    assertEquals(CloudAccess("Mine", hasPassword = false), to.access)
    isFromBefore = true
    try {
      server.connectionFor("birthday")
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, "too old" in e.message!!)
    }
  }

  @Test fun theLiveModel_isAskedOfTheServer_alsoBeforeAnythingIsKnownOfIt() = runTest {
    val server = server()
    assertThrows(NoLiveModelException::class.java) { runBlocking { server.liveAccess(null) } }
    cloudflare.bindings = FakeCloudflare.BY_HAND
    server.setUp()
    done()
    assertEquals(LiveAccess("after {}", "acc"), server().liveAccess(null))
    live = false
    assertEquals("It is off.", assertThrows(NoLiveModelException::class.java) { runBlocking { server.liveAccess("old") } }.message)
  }

  @Test fun aiAndApps_areSetOnTheServer() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    val server = server()
    server.setUp()
    done()
    server.turnApp("birthday", true)
    done()
    assertTrue(server.state.value.info!!.apps.getValue("birthday").on)
    server.chooseAi(AiPart.Text, AiAsked(AiChoice.OWN, "https://ai.example/v1", "m", "k"))
    done()
    assertEquals("""/cloud/api/v1/ai/text {"who":"own","url":"https://ai.example/v1","model":"m","key":"k"}""", told.last())
    assertEquals("own", server.state.value.ai?.text?.who)

    // The server sees a new secret only after some seconds.
    chatGptAfter = 2
    server.useChatGpt(AiPart.Text, "login")
    done()
    assertNull(server.state.value.error)
    assertEquals("chatgpt", server.state.value.ai?.text?.who)
    assertTrue("PUT workers/scripts/coco/secrets" in cloudflare.changes)
    login.account = null
    server.useChatGpt(AiPart.Text, "login")
    done()
    assertTrue("Sign in with Cloudflare first" in server.state.value.error!!)
  }
}

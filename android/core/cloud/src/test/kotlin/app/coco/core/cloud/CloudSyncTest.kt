package app.coco.core.cloud

import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.SealedStore
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncTest {
  private object Open : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private val cloudflare = FakeCloudflare()
  private val kv = MemoryKeyValueStore()
  private val asked = mutableListOf<String>()

  /** The new server's Coco Auth. */
  private val auth = MockEngine { req ->
    asked += "${req.url.host} ${req.url.encodedPath}"
    val json = headersOf(HttpHeaders.ContentType, "application/json")
    if (req.url.encodedPath == "/v1/token") respond("""{"accessToken":"a","refreshToken":"r","expiresIn":900,"session":{"id":"s1"}}""", headers = json)
    else if (req.headers[HttpHeaders.Authorization] != "Bearer a") respond("{}", HttpStatusCode.Unauthorized, json)
    else respond("""{"user":{"id":1,"username":"owner","kind":"owner","apps":["birthday"]}}""", headers = json)
  }
  private val account = CocoAccount(SecureTokenStore(MemoryKeyValueStore(), Open), "birthday", "Pixel", engine = auth)

  /** An AI service that knows one key and one model. */
  private val ai = MockEngine { req ->
    asked += req.url.toString()
    when {
      req.url.host == "api.exa.ai" || req.url.host == "api.search.tinyfish.ai" ->
        if (req.headers["X-API-Key"] == "right") respond("""{"results":[]}""") else respond("{}", HttpStatusCode.Unauthorized)
      req.headers[HttpHeaders.Authorization] != "Bearer right" -> respond("{}", HttpStatusCode.Unauthorized)
      req.url.encodedPath.endsWith("/decisions") || req.url.encodedPath.endsWith("/systemone") -> {
        val said = String(req.body.toByteArray())
        val systemOne = req.url.host == "openrouter.ai" || req.url.encodedPath.endsWith("/systemone")
        when {
          req.headers["Authorization"] != "Bearer right" -> respond("{}", HttpStatusCode.Unauthorized)
          systemOne && """"state":"Hi!"""" in said -> respond("""{"answers":{"greeting":{"type":"noul","noul":0.99}}}""")
          !systemOne && """"input":"Hi!"""" in said -> respond("""{"answers":[{"type":"predicate","name":"greeting","probability":0.99}]}""")
          else -> respond("{}", HttpStatusCode.BadRequest)
        }
      }
      req.url.encodedPath.endsWith("/audio/transcriptions") -> {
        val form = req.body.toByteArray().decodeToString()
        assertTrue(form, "filename=\"voice.wav\"" in form && "whisper-1" in form && "RIFF" in form)
        respond("""{"text":""}""")
      }
      "\"model\":\"m\"" !in req.body.toByteArray().decodeToString() -> respond("{}", HttpStatusCode.NotFound)
      else -> respond("""{"choices":[{"message":{"content":"hi"}}]}""")
    }
  }

  /** Waits for what was started (the calls run on threads of their own). */
  private suspend fun CoroutineScope.done() {
    while (coroutineContext.job.children.any()) coroutineContext.job.children.toList().joinAll()
  }

  private val mine = CloudAccess("acc", "Mine")

  /** What Coco on this phone gives; null: this app isn't let in. */
  private var pass: String? = "good"

  private fun CoroutineScope.sync(version: Long = 2, worker: String = "birthday"): CloudSync =
    CloudSync(account, worker, "Pixel", cloudflare.files(version), SealedStore(kv, Open), this, CloudflareApi({ pass ?: throw NotLetInException() }, cloudflare.engine), answers = { true }, checkAi = { part, own, key -> checkAi(part, own, key, ai) })

  @Test fun beingLetIn_setsUpTheServer_andSignsIn() = runTest {
    val sync = sync()
    var who = ""
    sync.connect(mine) { who = it.username }
    done()
    assertNull(sync.state.value.error)
    assertFalse(sync.state.value.busy)
    assertEquals("owner", who)
    assertEquals("owner", (account.state.value as AccountState.SignedIn).user.username)
    assertEquals(ServerUrls("https://coco-auth.me.workers.dev", "https://coco-birthday.me.workers.dev"), account.servers)
    assertEquals(listOf("coco-auth.me.workers.dev /v1/token", "coco-auth.me.workers.dev /v1/me"), asked)
    // Known after a restart, to keep the server up to date; forgotten when signing out.
    assertEquals(CloudAccess("acc", "Mine"), sync().state.value.access)
    sync.forget()
    assertNull(sync().state.value.access)
  }

  @Test fun whatCantWork_isSaidInWords_andNothingIsMade() = runTest {
    val sync = sync()
    pass = null
    sync.connect(mine)
    done()
    assertTrue(sync.state.value.error, "doesn't let this app in" in sync.state.value.error!!)
    pass = "x".repeat(40)
    sync.connect(mine)
    done()
    assertTrue(sync.state.value.error, "allow everything" in sync.state.value.error!!)
    assertEquals(emptyList<String>(), cloudflare.changes)
    assertTrue(account.state.value is AccountState.SignedOut)
  }

  @Test fun aServerSetUpByHand_isAskedAbout_andKeepsWhoIsSignedIn() = runTest {
    for (w in listOf("auth", "birthday")) {
      cloudflare.workers["coco-$w"] = "[]"
      cloudflare.domains["coco-$w"] = "$w.me.example"
    }
    account.servers = ServerUrls("https://auth.me.example", "https://birthday.me.example")
    account.signInWithSession("mine")
    asked.clear()
    val sync = sync()
    sync.connect(mine) { throw AssertionError("signed in again") }
    done()
    assertEquals("Mine", sync.state.value.byHand?.name)
    assertNull(sync.state.value.access)
    assertEquals(emptySet<String>(), cloudflare.uploads.keys)
    sync.takeOver()
    done()
    assertNull(sync.state.value.error)
    assertEquals(CloudAccess("acc", "Mine", tookOver = true), sync.state.value.access)
    assertNull(sync.state.value.byHand)
    assertEquals(emptyList<String>(), asked)
    assertTrue(account.isSignedIn)
  }

  @Test fun anOlderServer_isUpdatedByItself_orOffered() = runTest {
    SealedStore(kv, Open).write("access", CloudAccess("acc", "Mine", updatesItself = false), CloudAccess.serializer())
    for (w in listOf("auth", "birthday")) cloudflare.workers["coco-$w"] = """[{"type":"plain_text","name":"COCO_BUNDLE","text":"1 ${w}1"},{"type":"plain_text","name":"COCO_WANTS","text":"[]"}]"""
    val sync = sync()
    sync.check()
    done()
    assertTrue(sync.state.value.outdated)
    assertEquals(emptySet<String>(), cloudflare.uploads.keys)
    sync.setUpdatesItself(true)
    sync.check()
    done()
    assertEquals(setOf("coco-auth", "coco-birthday"), cloudflare.uploads.keys)
    assertFalse(sync.state.value.outdated)
  }

  @Test fun anAiServiceIsAskedFirst_andOnlyThenKept() = runTest {
    val sync = sync()
    sync.connect(mine)
    done()
    for ((own, key, says) in listOf(
      Triple(AiChoice.Own("http://ai.example/v1", "m"), "right", "https://"),
      Triple(AiChoice.Own("https://ai.example/v1", "m"), "wrong", "doesn't accept this key"),
      Triple(AiChoice.Own("https://ai.example/v1", "x"), "right", "model"),
    )) {
      sync.setAi(AiPart.Text, own, key)
      done()
      assertTrue(sync.state.value.error, says in sync.state.value.error!!)
      assertEquals(AiSetting(), sync.state.value.ai)
    }
    assertFalse("coco-ai" in cloudflare.settings)
  }

  @Test fun aServiceForVoice_hasToHear() = runTest {
    val sync = sync(worker = "mail")
    sync.connect(mine)
    done()
    sync.setAi(AiPart.Voice, AiChoice.Own("https://ai.example/v1", "whisper-1"), "wrong")
    done()
    assertTrue(sync.state.value.error, "doesn't accept this key" in sync.state.value.error!!)
    sync.setAi(AiPart.Voice, AiChoice.Own("https://ai.example/v1", "whisper-1"), "right")
    done()
    assertNull(sync.state.value.error)
    assertEquals("https://ai.example/v1/audio/transcriptions", asked.last())
    assertEquals("ai.example", sync.state.value.ai?.voice?.title)
  }

  @Test fun aDecisionModel_isAskedTheWayItsServiceKnows() = runTest {
    val sync = sync(worker = "mail")
    sync.connect(mine)
    done()
    sync.setAi(AiPart.Decide, AiChoice.Own(AiChoice.OPENROUTER, "typesafe/jev-1.16"), "wrong")
    done()
    assertEquals("OpenRouter doesn't accept this key.", sync.state.value.error)
    for ((address, called) in listOf(
      AiChoice.OPENROUTER to "https://openrouter.ai/api/v1/decisions",
      "https://ai.example/v1" to "https://ai.example/v1/decisions",
      "https://ai.example/v1/systemone/" to "https://ai.example/v1/systemone",
    )) {
      sync.setAi(AiPart.Decide, AiChoice.Own(address, "m"), "right")
      done()
      assertNull(sync.state.value.error)
      assertEquals(called, asked.last())
      assertEquals(AiChoice.Own(address, "m"), sync.state.value.ai?.decide)
    }
  }

  @Test fun aSearchEngine_hasToTakeTheKey() = runTest {
    val sync = sync(worker = "mail")
    sync.connect(mine)
    done()
    for (engine in listOf(AiChoice.Exa, AiChoice.TinyFish)) {
      sync.setAi(AiPart.Search, engine, "wrong")
      done()
      assertEquals("${engine.title} doesn't accept this key.", sync.state.value.error)
      sync.setAi(AiPart.Search, engine, "right")
      done()
      assertNull(sync.state.value.error)
      assertEquals(engine, sync.state.value.ai?.search)
    }
  }

  @Test fun whatWasChosenInCocoCloud_isSeenWithoutARestart() = runTest {
    val sync = sync()
    sync.connect(mine)
    done()
    cloudflare.workers["coco-ai"] = """[{"type":"plain_text","name":"AI_URL","text":"off"}]"""
    sync.lookAgain()
    done()
    assertEquals(AiSetting(AiChoice.Off), sync.state.value.ai)
  }

  @Test fun agreedToOnceForAllApps_aServerSetUpByHandIsntAskedAboutAgain() = runTest {
    cloudflare.workers["coco-auth"] = "[]"
    val sync = sync()
    sync.connect(mine.copy(tookOver = true))
    done()
    assertNull(sync.state.value.error)
    assertEquals(mine.copy(tookOver = true), sync.state.value.access)
  }

  @Test fun files_areTurnedOnApart() = runTest {
    val sync = sync(worker = "jobs")
    sync.connect(mine)
    done()
    assertNull(sync.state.value.error)
    assertEquals(false, sync.state.value.files)
    cloudflare.buckets = null
    sync.keepFiles()
    done()
    assertTrue(sync.state.value.error, "R2" in sync.state.value.error!!)
    cloudflare.buckets = mutableSetOf()
    sync.keepFiles()
    done()
    assertNull(sync.state.value.error)
    assertEquals(true, sync.state.value.files)
  }

  @Test fun aServerThatIsThere_isSignedInToAtOnce_andUpdatedAfterwards() = runTest {
    for (w in listOf("auth", "birthday")) cloudflare.workers["coco-$w"] = """[{"type":"plain_text","name":"COCO_BUNDLE","text":"1 ${w}1"},{"type":"plain_text","name":"COCO_WANTS","text":"[]"}]"""
    val sync = sync()
    var uploadsBefore = -1
    sync.connect(mine) { uploadsBefore = cloudflare.uploads.size }
    done()
    assertNull(sync.state.value.error)
    assertEquals(0, uploadsBefore)
    assertTrue(account.isSignedIn)
    assertEquals(setOf("coco-auth", "coco-birthday"), cloudflare.uploads.keys)
    assertFalse(sync.state.value.outdated)
  }

  @Test fun notLetInAnyMore_theAppGoesOn_andSaysSo() = runTest {
    val sync = sync()
    sync.connect(mine)
    done()
    pass = null
    sync.check()
    done()
    assertTrue(sync.state.value.locked)
    assertTrue(account.isSignedIn)
    pass = "good"
    sync.connect(mine)
    done()
    assertFalse(sync.state.value.locked)
  }
}

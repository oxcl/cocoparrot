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
  private val account = CocoAccount(SecureTokenStore(MemoryKeyValueStore(), Open, ServerUrls("", "")), "birthday", "Pixel", engine = auth)

  /** An AI service that knows one key and one model. */
  private val ai = MockEngine { req ->
    asked += req.url.toString()
    when {
      req.headers[HttpHeaders.Authorization] != "Bearer right" -> respond("{}", HttpStatusCode.Unauthorized)
      "\"model\":\"m\"" !in req.body.toByteArray().decodeToString() -> respond("{}", HttpStatusCode.NotFound)
      else -> respond("""{"choices":[{"message":{"content":"hi"}}]}""")
    }
  }

  /** Waits for what was started (the calls run on threads of their own). */
  private suspend fun CoroutineScope.done() {
    while (coroutineContext.job.children.any()) coroutineContext.job.children.toList().joinAll()
  }

  private val page = FakeLogin()

  private fun CoroutineScope.sync(version: Long = 2, worker: String = "birthday", others: OtherLogins = OtherLogins { null }): CloudSync {
    val login = page.login(SealedStore(kv, Open), others = others)
    return CloudSync(account, worker, "Pixel", cloudflare.files(version), SealedStore(kv, Open), this, login, CloudflareApi(login::token, cloudflare.engine), answers = { true }, checkAi = { own, key -> checkAi(own, key, ai) })
  }

  @Test fun aPastedToken_setsUpTheServer_andSignsIn() = runTest {
    val sync = sync()
    var who = ""
    sync.signIn(page) { who = it.username }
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
    page.refuses = true
    sync.signIn(page)
    done()
    assertTrue(sync.state.value.error, "You didn't let the app in" in sync.state.value.error!!)
    page.refuses = false
    page.access = "x".repeat(40)
    sync.signIn(page)
    done()
    assertTrue(sync.state.value.error, "allow everything" in sync.state.value.error!!)
    page.access = "good"
    cloudflare.accounts = ""
    sync.signIn(page)
    done()
    assertTrue(sync.state.value.error, "didn't give the app an account" in sync.state.value.error!!)
    assertEquals(emptyList<String>(), cloudflare.changes)
    assertTrue(account.state.value is AccountState.SignedOut)
  }

  @Test fun withSeveralAccounts_itAsksWhich() = runTest {
    cloudflare.accounts = """{"id":"other","name":"Work"},{"id":"acc","name":"Mine"}"""
    val sync = sync()
    sync.signIn(page)
    done()
    assertEquals(listOf("Work", "Mine"), sync.state.value.choices.map { it.name })
    assertEquals(emptyList<String>(), cloudflare.changes)
    sync.choose(sync.state.value.choices.last())
    done()
    assertEquals("Mine", sync.state.value.access?.accountName)
    assertTrue(account.isSignedIn)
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
    sync.signIn(page) { throw AssertionError("signed in again") }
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
    SealedStore(kv, Open).write("login", CloudLogin.Grant("r0", "good", Long.MAX_VALUE), CloudLogin.Grant.serializer())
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
    sync.signIn(page)
    done()
    for ((own, key, says) in listOf(
      Triple(AiChoice.Own("http://ai.example/v1", "m"), "right", "https://"),
      Triple(AiChoice.Own("https://ai.example/v1", "m"), "wrong", "doesn't accept this key"),
      Triple(AiChoice.Own("https://ai.example/v1", "x"), "right", "model"),
    )) {
      sync.setAi(own, key)
      done()
      assertTrue(sync.state.value.error, says in sync.state.value.error!!)
      assertNull(sync.state.value.ai)
    }
    assertFalse("coco-ai" in cloudflare.settings)
  }

  @Test fun files_areAskedForApart_withTheRightToThem() = runTest {
    val sync = sync(worker = "jobs")
    sync.signIn(page)
    done()
    assertNull(sync.state.value.error)
    assertEquals(false, sync.state.value.files)
    assertFalse("r2" in page.asked.single().parameters["scope"]!!)

    // Another account than the server's: nothing is made there.
    cloudflare.accounts = """{"id":"other","name":"Work"}"""
    sync.keepFiles(page)
    done()
    assertTrue(sync.state.value.error, "on the account Mine" in sync.state.value.error!!)
    assertTrue(sync.state.value.signInAgain)
    assertEquals(emptyList<String>(), cloudflare.askedR2)

    cloudflare.accounts = """{"id":"acc","name":"Mine"}"""
    cloudflare.buckets = null
    sync.keepFiles(page)
    done()
    assertTrue("workers-r2.write" in page.asked.last().parameters["scope"]!!)
    assertTrue(sync.state.value.error, "R2" in sync.state.value.error!!)
    // R2 is turned on by now: the right is there, so Cloudflare's page isn't opened again.
    cloudflare.buckets = mutableSetOf()
    val opened = page.opened
    sync.keepFiles(page)
    done()
    assertNull(sync.state.value.error)
    assertEquals(true, sync.state.value.files)
    assertEquals(opened, page.opened)
    assertEquals("Mine", sync.state.value.access?.accountName)
  }

  @Test fun files_areTurnedOn_withTheSignInOfAnotherApp() = runTest {
    val sync = sync(worker = "jobs", others = { files -> "good".takeIf { files } })
    sync.signIn(page)
    done()
    sync.keepFiles(page)
    done()
    assertNull(sync.state.value.error)
    assertEquals(true, sync.state.value.files)
    assertEquals(1, page.opened)
  }

  @Test fun givingUp_stopsWaiting_andTakenBackLater_itAsksAgain() = runTest {
    val sync = sync()
    sync.signIn({})
    testScheduler.runCurrent()
    assertTrue(sync.state.value.waiting)
    sync.stopWaiting()
    done()
    assertFalse(sync.state.value.busy)
    assertNull(sync.state.value.error)

    sync.signIn(page)
    done()
    assertEquals(1, page.opened)
    page.now += 3_600_000
    page.takenBack = true
    sync.check()
    done()
    assertTrue(sync.state.value.signInAgain)
    assertTrue(account.isSignedIn)
    page.takenBack = false
    sync.signIn(page)
    done()
    assertFalse(sync.state.value.signInAgain)
    assertEquals(2, page.opened)
  }

  @Test fun anotherAppIsIn_noBrowserIsNeeded_unlessThePersonWantsAnother() = runTest {
    cloudflare.workers["coco-auth"] = "[]"
    val sync = sync(others = { "good" })
    sync.signIn(page)
    done()
    assertEquals("Mine", sync.state.value.byHand?.name)
    assertEquals(0, page.opened)
    sync.dismiss()
    sync.signIn(page)
    done()
    assertEquals(1, page.opened)
  }
}

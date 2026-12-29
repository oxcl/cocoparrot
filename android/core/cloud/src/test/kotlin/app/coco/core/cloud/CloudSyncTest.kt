package app.coco.core.cloud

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

  private val kv = MemoryKeyValueStore()
  private var infoIs = """{"server":7,"oldest":{"birthday":0},"cloud":"https://coco.test/cloud","apps":{"birthday":{"on":true,"address":"https://coco.test/birthday"}},"ai":{"text":true,"voice":false,"search":false,"decide":true},"files":{"jobs":true,"mail":false}}"""
  private val engine = MockEngine { req ->
    val json = headersOf(HttpHeaders.ContentType, "application/json")
    when (req.url.encodedPath) {
      "/auth/v1/login/app-code" ->
        if (""""code":"once"""" in req.body.toByteArray().decodeToString()) respond("""{"accessToken":"a","refreshToken":"r","expiresIn":900,"session":{"id":"s1"},"user":{"id":1,"username":"owner","kind":"owner","apps":["birthday"]}}""", headers = json)
        else respond("""{"error":"invalid_code"}""", HttpStatusCode.BadRequest, json)
      "/birthday/info" -> if (req.headers[HttpHeaders.Authorization] == "Bearer a") respond(infoIs, headers = json) else respond("{}", HttpStatusCode.Unauthorized, json)
      else -> respond("""{"error":"not_found"}""", HttpStatusCode.NotFound, json)
    }
  }
  private val account = CocoAccount(SecureTokenStore(MemoryKeyValueStore(), Open), "birthday", "Pixel", engine = engine)

  /** Waits for what was started (the calls run on threads of their own). */
  private suspend fun CoroutineScope.done() {
    while (coroutineContext.job.children.any()) coroutineContext.job.children.toList().joinAll()
  }

  private fun CoroutineScope.sync() = CloudSync(account, SealedStore(kv, Open), this) { serverInfo(account.servers.serverUrl, account, engine) }
  private fun given(code: String) = Connection("https://coco.test/auth", "https://coco.test/birthday", code, CloudAccess("Mine"))

  @Test fun whatCocoCloudGives_signsIn_andSaysWhatWorks() = runTest {
    val sync = sync()
    var who = ""
    sync.connect(given("once")) { who = it.username }
    assertTrue(sync.state.value.busy)
    done()
    assertNull(sync.state.value.error)
    assertFalse(sync.state.value.busy)
    assertEquals("owner", who)
    assertEquals(ServerUrls("https://coco.test/auth", "https://coco.test/birthday"), account.servers)
    assertEquals(listOf(true, false, false, true, false), AiPart.entries.map { sync.state.value.ai!![it] })
    assertEquals(mapOf("jobs" to true, "mail" to false), sync.state.value.info!!.files)
    // Known after a restart; forgotten when signing out.
    assertEquals(CloudAccess("Mine"), sync().state.value.access)
    sync.forget()
    assertNull(sync().state.value.access)
  }

  @Test fun aCodeThatIsOver_isSaidInWords() = runTest {
    val sync = sync()
    sync.connect(given("old"))
    done()
    assertTrue(sync.state.value.error, "didn't work" in sync.state.value.error!!)
    assertFalse(account.isSignedIn || sync.state.value.access != null)
  }

  @Test fun aServerThatCantBeAsked_changesNothing() = runTest {
    val sync = sync()
    sync.check()
    done()
    assertNull(sync.state.value.info)
    sync.connect(given("once"))
    done()
    infoIs = "<html>"
    sync.check()
    done()
    assertEquals(7L, sync.state.value.info?.server)
  }
}

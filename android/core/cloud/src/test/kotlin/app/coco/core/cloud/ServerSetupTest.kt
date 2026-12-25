package app.coco.core.cloud

import app.coco.core.network.CocoJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ServerSetupTest {
  /** Workers at the made-up Cloudflare, with the text of their settings. */
  private val workers = mutableMapOf<String, String>()
  private val changes = mutableListOf<String>()
  private val uploads = mutableMapOf<String, String>()
  private var refuseUpload = false

  private val api = CloudflareApi({ "token" }, MockEngine { req ->
    val path = req.url.encodedPath.removePrefix("/client/v4/accounts/acc/")
    val body = req.body.toByteArray().decodeToString()
    if (req.method != HttpMethod.Get) changes += "${req.method.value} $path"
    fun ok(result: String) = respond("""{"success":true,"errors":[],"result":$result}""")
    when {
      path == "workers/subdomain" -> ok("""{"subdomain":"me"}""")
      path == "workers/scripts" -> ok(workers.keys.joinToString(",", "[", "]") { """{"id":"$it"}""" })
      path.endsWith("/settings") -> ok("""{"bindings":${workers[path.split("/")[2]] ?: "[]"}}""")
      path == "d1/database" && req.method == HttpMethod.Get -> ok("""[{"uuid":"db","name":"${req.url.parameters["name"]}"}]""")
      path.endsWith("time_travel/bookmark") -> ok("""{"bookmark":"before"}""")
      path.endsWith("/query") -> ok("""[{"results":[]}]""")
      path.startsWith("workers/scripts/") && path.count { it == '/' } == 2 ->
        if (refuseUpload) respond("""{"success":false,"errors":[{"code":10021,"message":"No"}]}""", HttpStatusCode.BadRequest)
        else ok("{}").also { uploads[path.split("/")[2]] = body }
      else -> ok("{}")
    }
  })

  private fun bundle(worker: String, version: Long, services: String = "") = """
    {"version":$version,"hash":"$worker$version","worker":"$worker","name":"coco-$worker","main":"index.js","compatibilityDate":"2026-12-01",
     "modules":[{"name":"index.js","type":"application/javascript+module","file":"0"}],"vars":{"AT":"{auth} {self}"},
     "secrets":${if (worker == "auth") """["PASSWORD_PEPPER"]""" else "[]"},"services":[$services],
     "database":{"binding":"DB","name":"coco-$worker","migrations":[{"name":"1.sql","file":"0"}]}}"""

  private val calls = """{"binding":"AUTH","service":"coco-auth","required":true},{"binding":"CALENDAR","service":"coco-calendar"}"""

  private fun setup(version: Long = 2) = ServerSetup(api, "acc", { path ->
    when (path) {
      "auth/manifest.json" -> bundle("auth", version).encodeToByteArray()
      "birthday/manifest.json" -> bundle("birthday", version, calls).encodeToByteArray()
      else -> "code".encodeToByteArray()
    }
  }) { true }

  private fun made(worker: String, version: Long) = """[{"type":"plain_text","name":"COCO_BUNDLE","text":"$version $worker$version"},{"type":"plain_text","name":"COCO_WANTS","text":"[]"}]"""

  @Test fun setsUpBoth_andLeavesOutWhatIsNotThere() = runTest {
    val at = setup().setUp("birthday")
    assertEquals(ServerAddresses("https://coco-auth.me.workers.dev", "https://coco-birthday.me.workers.dev"), at)
    val birthday = uploads.getValue("coco-birthday")
    assertTrue(birthday.contains("https://coco-auth.me.workers.dev https://coco-birthday.me.workers.dev"))
    assertTrue(birthday.contains(""""service":"coco-auth""""))
    assertFalse(birthday.contains(""""type":"service","name":"CALENDAR""""))
    assertTrue(uploads.getValue("coco-auth").contains("secret_text"))
  }

  @Test fun aServerSetUpByHandIsLeftAlone() = runTest {
    workers["coco-auth"] = """[{"type":"secret_text","name":"PASSWORD_PEPPER"}]"""
    try {
      setup().setUp("birthday")
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message!!.contains("Nothing was changed"))
    }
    assertEquals(emptyList<String>(), changes)
    assertEquals(null, setup().isOutdated("birthday"))
  }

  @Test fun anOlderServerIsUpdated_withItsSecrets_aNewerOneIsNot() = runTest {
    workers["coco-auth"] = made("auth", 1)
    workers["coco-birthday"] = made("birthday", 3)
    assertEquals(true, setup().isOutdated("birthday"))
    setup().setUp("birthday")
    assertEquals(setOf("coco-auth"), uploads.keys)
    assertTrue(uploads.getValue("coco-auth").contains(""""keep_bindings":["secret_text"]"""))
    assertFalse(uploads.getValue("coco-auth").contains(""""type":"secret_text""""))
  }

  @Test fun aRefusedUpdatePutsTheDatabaseBack() = runTest {
    workers["coco-auth"] = made("auth", 1)
    workers["coco-birthday"] = made("birthday", 2)
    refuseUpload = true
    try {
      setup().setUp("birthday")
      fail()
    } catch (e: CloudflareException) {
      assertEquals(10021, e.code)
    }
    assertEquals("POST d1/database/db/time_travel/restore", changes.last())
  }
}

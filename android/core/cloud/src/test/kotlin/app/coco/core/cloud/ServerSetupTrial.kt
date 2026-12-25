package app.coco.core.cloud

import app.coco.core.network.CocoHttp
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The whole of [ServerSetup] against Cloudflare itself. Runs only with COCO_TRIAL_TOKEN, COCO_TRIAL_ACCOUNT and
 * COCO_TRIAL_BUNDLES (made by scripts/bundle-server.mjs; its names changed, so that nothing real is touched).
 */
class ServerSetupTrial {
  @Test fun setsUpSignsInAndUpdates() = runBlocking {
    val token = System.getenv("COCO_TRIAL_TOKEN").orEmpty()
    assumeTrue(token.isNotEmpty())
    val bundles = File(System.getenv("COCO_TRIAL_BUNDLES"))
    val api = CloudflareApi({ token })
    val setup = ServerSetup(api, System.getenv("COCO_TRIAL_ACCOUNT"), { File(bundles, it).readBytes() }) { url ->
      runCatching { CocoHttp.client(url).get("health") }.onFailure { println("$url: $it") }.isSuccess
    }
    for (worker in System.getenv("COCO_TRIAL_WORKERS").split(" ")) {
      var last = System.currentTimeMillis()
      val at = setup.setUp(worker) { val now = System.currentTimeMillis(); println("  +${now - last} ms\n$it"); last = now }
      println("  +${System.currentTimeMillis() - last} ms\n$at")
      assertEquals(false, setup.isOutdated(worker))
      val auth = CocoHttp.client(at.auth)
      val pair = auth.post("v1/token") { setBody(mapOf("refreshToken" to setup.signIn(worker, "Trial phone"))) }.body<JsonObject>()
      val access = pair.getValue("accessToken").jsonPrimitive.content
      val me = auth.get("v1/me") { header("Authorization", "Bearer $access") }.body<JsonObject>()
      assertEquals("owner", me.getValue("user").jsonObject.getValue("kind").jsonPrimitive.content)
      val path = System.getenv("COCO_TRIAL_PATH_$worker")
      println("$path: " + CocoHttp.client(at.server).get(path) { header("Authorization", "Bearer $access") }.body<JsonObject>().toString().take(300))
    }
  }
}

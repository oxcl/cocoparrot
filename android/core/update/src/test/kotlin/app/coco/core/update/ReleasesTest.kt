package app.coco.core.update

import app.coco.core.common.MemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
  private val day = 86_400_000L
  private var clock = 100 * day
  private var asked = 0
  private var status = HttpStatusCode.OK
  private var release = "birthday"
  private var title = "Coco Birthday 0.1.900"
  private val kv = MemoryKeyValueStore()
  private val github = MockEngine { req ->
    asked++
    assertEquals("https://api.github.com/repos/oxcl/cocoparrot/releases/tags/$release", req.url.toString())
    respond("""{"name":"$title","assets":[]}""", status, headersOf(HttpHeaders.ContentType, "application/json"))
  }
  private fun app(installed: Long?) = Releases("birthday", installed, kv, github, { clock })

  @Test fun aNewerBuild_isFound_onceADay_andRemembered() = runTest {
    val new = NewVersion("0.1.900", "https://github.com/oxcl/cocoparrot/releases/download/birthday/coco-birthday.apk")
    assertEquals(new, app(800).look())
    assertEquals(new, app(800).look())
    assertEquals(1, asked)
    status = HttpStatusCode.Forbidden
    clock += day
    assertEquals(new, app(800).look())
    assertEquals(2, asked)
    // Installed: nothing more to say.
    assertNull(app(900).known())
    assertNull(app(901).known())
  }

  @Test fun nothingIsAsked_forAStoresApp_orWhenTurnedOff() = runTest {
    assertNull(app(null).look())
    app(800).looks = false
    assertNull(app(800).look())
    assertEquals(0, asked)
    app(800).looks = true
    assertEquals("0.1.900", app(800).look()?.name)
  }

  @Test fun everyApp_findsItsOwnRelease() = runTest {
    assertEquals(listOf("birthday", "mail", "cloud"), listOf("birthday", "cocomail", "cloud").map { Releases.releaseOf("com.cocoparrot.$it") })
    release = "cloud"
    title = "Coco Cloud 0.1.900"
    assertEquals("https://github.com/oxcl/cocoparrot/releases/download/cloud/coco-cloud.apk", Releases("cloud", 800, kv, github, { clock }).look()?.download)
  }

  @Test fun aNameWithoutAVersion_isNoNews() = runTest {
    title = "Something else"
    assertNull(app(800).look())
  }

  @Test fun itAsksOnceAWeek() {
    assertTrue(app(800).takeTurnToAsk())
    clock += 6 * day
    assertFalse(app(800).takeTurnToAsk())
    clock += day
    assertTrue(app(800).takeTurnToAsk())
  }
}

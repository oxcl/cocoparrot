package app.coco.core.ai

import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateClientTest {
  private val requests = mutableListOf<TranslateRequest>()

  /** A server that "translates" by upper-casing and says everything is Armenian. */
  private fun client(path: String = "v1/translate", status: HttpStatusCode = HttpStatusCode.OK): TranslateClient {
    val engine = MockEngine { req ->
      val body = CocoJson.decodeFromString<TranslateRequest>(String(req.body.toByteArray()))
      requests += body
      if (status != HttpStatusCode.OK) respond("""{"error":"ai_unavailable"}""", status, headersOf(HttpHeaders.ContentType, "application/json"))
      else respond(
        CocoJson.encodeToString(TranslateResponse(body.target, body.texts.map { Translated(it.uppercase(), "hy") })),
        HttpStatusCode.OK,
        headersOf(HttpHeaders.ContentType, "application/json"),
      )
    }
    return TranslateClient(CocoHttp.client(baseUrl = { "https://example.test/api/" }, engine = engine, auth = null), path)
  }

  @Test fun translatesInOrderAndRemembersAnswers() = runTest {
    val c = client()
    val first = c.translate(listOf("a", "b", "a"), "en")
    assertEquals(listOf("A", "B", "A"), first.map { it.text })
    assertEquals(listOf("hy", "hy", "hy"), first.map { it.from })
    assertEquals(listOf(listOf("a", "b")), requests.map { it.texts }) // the duplicate went once
    c.translate(listOf("b", "c"), "en")
    assertEquals(listOf("c"), requests.last().texts) // "b" came from memory
    c.translate(listOf("b"), "fa")
    assertEquals(listOf("b"), requests.last().texts) // another target is another translation
    assertEquals("en", requests[0].target)
  }

  @Test fun freshSkipsMemoryAndAsksTheServerToSkipItsCache() = runTest {
    val c = client()
    c.translate(listOf("a"), "en")
    c.translate(listOf("a"), "en", fresh = true)
    assertEquals(listOf(false, true), requests.map { it.fresh })
    c.translate(listOf("a"), "en") // the fresh answer is what's remembered now
    assertEquals(2, requests.size)
  }

  @Test fun longTextsGoInPiecesAndComeBackTogether() = runTest {
    val c = client()
    val para = "x".repeat(4_000)
    val text = "$para\n\n$para\n\n$para"
    val out = c.translate(listOf(text), "en")
    assertTrue(requests.flatMap { it.texts }.all { it.length <= TranslateClient.MAX_PIECE })
    assertEquals(text.uppercase().replace("\n\n", "\n"), out.single().text)
  }

  @Test fun splitAndBatch() {
    assertEquals(listOf("short"), TranslateClient.split("short"))
    val pieces = TranslateClient.split("a".repeat(7_000), 3_000)
    assertEquals(listOf(3_000, 3_000, 1_000), pieces.map { it.length })
    val batches = TranslateClient.batches((1..95).map { "t$it" })
    assertEquals(listOf(40, 40, 15), batches.map { it.size })
    assertEquals(2, TranslateClient.batches(listOf("a".repeat(20_000), "b".repeat(20_000))).size)
  }

  @Test(expected = Exception::class) fun failuresSurface() = runTest {
    client(status = HttpStatusCode.BadGateway).translate(listOf("a"), "en")
  }

  /** OkHttp gives up after 10 s of silence unless told otherwise, and a model can take longer. */
  @Test fun translationsMayTakeLong() = runTest {
    var timeouts: HttpTimeoutConfig? = null
    val engine = MockEngine { req ->
      timeouts = req.getCapabilityOrNull(HttpTimeoutCapability)
      respond("""{"target":"en","from":"hy","text":"x"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    TranslateClient(CocoHttp.client(baseUrl = { "https://example.test/" }, engine = engine, auth = null), "t").document(Document(text = "a"), "en")
    assertEquals(TranslateClient.TIMEOUT_MS, timeouts?.socketTimeoutMillis)
    assertEquals(TranslateClient.TIMEOUT_MS, timeouts?.requestTimeoutMillis)
    assertEquals(15_000L, timeouts?.connectTimeoutMillis)
  }
}

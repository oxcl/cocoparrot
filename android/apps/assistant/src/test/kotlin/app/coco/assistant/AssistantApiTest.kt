package app.coco.assistant

import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Hearing
import app.coco.assistant.data.Role
import app.coco.core.network.BearerTokenProvider
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/** The voice's stream against a real HTTP server on this machine. */
class AssistantApiTest {
  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { executor = Executors.newCachedThreadPool() }
  private val signedIn = object : BearerTokenProvider {
    override suspend fun accessToken() = "t"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }
  private val api by lazy { AssistantApi({ "http://127.0.0.1:${server.address.port}" }, signedIn) }

  @After fun stop() = server.stop(0)

  @Test fun `a recording is sent as a file, events arrive while it is worked on, and cancelling stops it`() = runBlocking {
    val asked = CompletableDeferred<String>()
    val left = CompletableDeferred<Unit>()
    server.createContext("/api/v1/hear") { x ->
      asked.complete(x.requestHeaders.getFirst("Authorization") + " " + x.requestHeaders.getFirst("Content-Type") + " " + x.requestBody.readBytes().decodeToString())
      x.sendResponseHeaders(200, 0)
      x.responseBody.write("{\"type\":\"said\",\"role\":\"user\",\"text\":\"Hé\"}\n\n{\"type\":\"working\"}\n{\"type\":\"speaking\",\"role\":\"assistant\",\"text\":\"Hi.\",\"language\":\"en\"}\n".encodeToByteArray())
      x.responseBody.flush()
      try {
        while (true) {
          Thread.sleep(50)
          x.responseBody.write('\n'.code)
          x.responseBody.flush()
        }
      } catch (_: java.io.IOException) {
        left.complete(Unit)
      }
    }
    server.start()
    val got = mutableListOf<CallEvent>()
    val all = CompletableDeferred<Unit>()
    val call = launch {
      api.hear("RIFFsound".encodeToByteArray(), Hearing("c1", "UTC", locked = true, away = false, speaking = false, apps = listOf("X"))) {
        got += it
        if (got.size == 3) all.complete(Unit)
      }
    }
    withTimeout(10_000) { all.await() }
    assertEquals(listOf(CallEvent.Said(Role.User, "Hé"), CallEvent.Working, CallEvent.Speaking(Role.Assistant, "Hi.", "en")), got)
    val body = asked.await()
    assertTrue(body, body.startsWith("Bearer t multipart/form-data; boundary="))
    assertTrue(body, Regex("name=\"?file\"?; filename=\"audio.wav\"").containsMatchIn(body) && "RIFFsound" in body)
    assertTrue(body, """{"conversation":"c1","timeZone":"UTC","locked":true,"away":false,"speaking":false,"languages":[],"apps":["X"],"did":[]}""" in body)
    call.cancelAndJoin()
    withTimeout(10_000) { left.await() }
  }

  @Test fun `warming up never fails`() = runBlocking {
    var path = ""
    server.createContext("/") { x ->
      path = x.requestURI.path
      x.sendResponseHeaders(500, -1)
    }
    server.start()
    api.warmUp()
    assertEquals("/health", path)
  }
}

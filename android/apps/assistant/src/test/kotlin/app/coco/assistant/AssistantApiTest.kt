package app.coco.assistant

import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Offer
import app.coco.assistant.data.Question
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

/** The call's stream against a real HTTP server on this machine. */
class AssistantApiTest {
  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { executor = Executors.newCachedThreadPool() }
  private val signedIn = object : BearerTokenProvider {
    override suspend fun accessToken() = "t"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }
  private val api by lazy { AssistantApi({ "http://127.0.0.1:${server.address.port}" }, signedIn) }

  @After fun stop() = server.stop(0)

  @Test fun `events arrive while the call runs, and cancelling hangs up`() = runBlocking {
    val asked = CompletableDeferred<String>()
    val left = CompletableDeferred<Unit>()
    server.createContext("/api/v1/call") { x ->
      asked.complete(x.requestHeaders.getFirst("Authorization") + " " + x.requestBody.readBytes().decodeToString())
      x.sendResponseHeaders(200, 0)
      x.responseBody.write("{\"type\":\"answer\",\"sdp\":\"v=0\"}\n\n{\"type\":\"speaking\",\"role\":\"user\",\"text\":\"Hé\"}\n".encodeToByteArray())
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
    val both = CompletableDeferred<Unit>()
    val call = launch {
      api.call(Offer("c1", "v=0 offer", "Asia/Yerevan", locked = false, voice = "cove")) {
        got += it
        if (got.size == 2) both.complete(Unit)
      }
    }
    withTimeout(10_000) { both.await() }
    assertEquals(listOf(CallEvent.Answer("v=0"), CallEvent.Speaking(Role.User, "Hé")), got)
    assertEquals("""Bearer t {"conversation":"c1","sdp":"v=0 offer","timeZone":"Asia/Yerevan","locked":false,"voice":"cove","languages":[]}""", asked.await())
    call.cancelAndJoin()
    withTimeout(10_000) { left.await() }
  }

  @Test fun `a recording is sent as a file, with the conversation it belongs to`() = runBlocking {
    var type = ""
    var body = ""
    server.createContext("/api/v1/ask") { x ->
      type = x.requestHeaders.getFirst("Content-Type")
      body = x.requestBody.readBytes().decodeToString()
      x.sendResponseHeaders(200, 0)
      x.responseBody.use { it.write("{\"type\":\"said\",\"role\":\"user\",\"text\":\"Hi\"}\n{\"type\":\"said\",\"role\":\"assistant\",\"text\":\"Hello\",\"language\":\"en\"}\n".encodeToByteArray()) }
    }
    server.start()
    val got = mutableListOf<CallEvent>()
    api.ask("RIFFsound".encodeToByteArray(), Question("c1", "UTC", locked = true)) { got += it }
    assertEquals(listOf(CallEvent.Said(Role.User, "Hi"), CallEvent.Said(Role.Assistant, "Hello", "en")), got)
    assertTrue(type, type.startsWith("multipart/form-data; boundary="))
    assertTrue(body, Regex("name=\"?file\"?; filename=\"audio.wav\"").containsMatchIn(body) && "RIFFsound" in body)
    assertTrue(body, """{"conversation":"c1","timeZone":"UTC","locked":true,"languages":[]}""" in body)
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

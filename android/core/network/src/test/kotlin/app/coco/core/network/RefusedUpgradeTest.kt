package app.coco.core.network

import io.ktor.client.plugins.websocket.webSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A refused WebSocket upgrade over real HTTP, with the engine the apps use: a mock engine wouldn't show it. */
class RefusedUpgradeTest {
  /** Answers every request with [status] and [body]; [seen] gets each request's Authorization header. */
  private fun server(status: String, body: String, seen: MutableList<String?> = mutableListOf()): ServerSocket {
    val server = ServerSocket(0)
    thread(isDaemon = true) {
      while (!server.isClosed) {
        val socket = runCatching { server.accept() }.getOrNull() ?: break
        socket.use {
          val head = it.getInputStream().bufferedReader().lineSequence().takeWhile(String::isNotEmpty).toList()
          seen += head.firstOrNull { line -> line.startsWith("Authorization:", ignoreCase = true) }?.substringAfter(": ")
          it.getOutputStream().write(
            "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
          )
        }
      }
    }
    return server
  }

  private fun refusal(status: String, body: String): ApiException = server(status, body).use { server ->
    val client = CocoHttp.client({ "http://localhost:${server.localPort}" }, websockets = true)
    runBlocking {
      try {
        client.webSocket("ws://localhost:${server.localPort}/socket") {}
        throw AssertionError("connected")
      } catch (e: ApiException) {
        e
      }
    }
  }

  @Test fun theStatusAndCode_arriveAsAnApiException() {
    val e = refusal("409 Conflict", """{"error":"push_not_registered","message":"Choose this connection first"}""")
    assertEquals(409, e.status)
    assertEquals("push_not_registered", e.code)
    assertEquals("Choose this connection first", e.message)
    assertEquals("device_not_registered", refusal("403 Forbidden", """{"error":"device_not_registered"}""").code)
    assertEquals(503, refusal("503 Service Unavailable", "").status)
  }

  @Test fun a401_isStillRetriedWithAFreshToken() {
    val seen = mutableListOf<String?>()
    server("401 Unauthorized", """{"error":"unauthorized"}""", seen).use { server ->
      val tokens = object : BearerTokenProvider {
        override suspend fun accessToken() = "old"
        override suspend fun refreshAfterRejected(rejected: String) = "new"
      }
      val client = CocoHttp.client({ "http://localhost:${server.localPort}" }, auth = tokens, websockets = true)
      val status = runBlocking {
        runCatching { client.webSocket("ws://localhost:${server.localPort}/socket") {} }.exceptionOrNull()
      }
      assertEquals(401, (status as ApiException).status)
      assertEquals(listOf<String?>("Bearer old", "Bearer new"), seen)
    }
  }

  @Test fun temporaryErrors() {
    fun temporary(status: Int) = ApiException(status, null, "").isTemporary
    assertEquals(listOf(true, true, true, true), listOf(500, 503, 408, 429).map(::temporary))
    assertEquals(listOf(false, false, false, false), listOf(400, 401, 403, 409).map(::temporary))
  }
}

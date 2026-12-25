package app.coco.core.network

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/** The live socket over real TCP, against a server that greets each connection with its number and then ends it. */
class LiveSocketTest {
  private fun accept(socket: Socket) {
    val head = socket.getInputStream().bufferedReader().lineSequence().takeWhile(String::isNotEmpty).toList()
    val key = head.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(": ")
    val answer = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
    socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $answer\r\n\r\n".toByteArray())
  }

  private fun framesFrom(end: (Socket) -> Unit): List<String> = ServerSocket(0).use { server ->
    thread(isDaemon = true) {
      var n = 0
      while (!server.isClosed) {
        val socket = runCatching { server.accept() }.getOrNull() ?: break
        runCatching {
          accept(socket)
          socket.getOutputStream().write(byteArrayOf(0x81.toByte(), 1, ('0'.code + ++n).toByte()))
          socket.getOutputStream().flush()
          Thread.sleep(50)
          end(socket)
        }
      }
    }
    val client = CocoHttp.client({ "http://localhost:${server.localPort}" }, websockets = true)
    // The pings go on while the connection ends.
    runBlocking { withTimeout(20_000) { client.liveTextFrames({ "http://localhost:${server.localPort}/ws" }, pingEveryMs = 1, backoff = { 10 }).take(20).toList() } }
  }

  private val expected = List(20) { ('0'.code + ((it + 1))).toChar().toString() }

  @Test fun connectsAgain_afterTheServerClosed() = assertEquals(expected, framesFrom { socket ->
    socket.getOutputStream().write(byteArrayOf(0x88.toByte(), 2, 0x03, 0xE9.toByte()))
    socket.close()
  })

  @Test fun connectsAgain_afterTheConnectionBroke() = assertEquals(expected, framesFrom { socket ->
    socket.setSoLinger(true, 0) // a reset, as when the network goes away
    socket.close()
  })

  /** The network is gone and nothing says so: pings stay unanswered. */
  @Test fun connectsAgain_whenNoPongComes() = ServerSocket(0).use { server ->
    val open = java.util.concurrent.CopyOnWriteArrayList<Socket>() // kept, so that nothing closes them
    thread(isDaemon = true) {
      var n = 0
      while (!server.isClosed) {
        val socket = runCatching { server.accept() }.getOrNull() ?: break
        open += socket
        accept(socket)
        socket.getOutputStream().write(byteArrayOf(0x81.toByte(), 1, ('0'.code + ++n).toByte()))
        socket.getOutputStream().flush()
      }
    }
    val client = CocoHttp.client({ "http://localhost:${server.localPort}" }, websockets = true)
    val frames = runBlocking {
      withTimeout(20_000) { client.liveTextFrames({ "http://localhost:${server.localPort}/ws" }, pingEveryMs = 20, pongWithinMs = 50, backoff = { 10 }).take(3).toList() }
    }
    assertEquals(listOf("1", "2", "3"), frames)
  }
}

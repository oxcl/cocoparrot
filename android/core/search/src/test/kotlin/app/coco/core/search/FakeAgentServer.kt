package app.coco.core.search

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** A real HTTP server on this machine that answers `POST …/search/agent` with a chunked stream written by [answer]. */
class FakeAgentServer(private val answer: Response.() -> Unit) : AutoCloseable {
  class Request(val line: String, val headers: Map<String, String>, val body: String)

  /** What the server writes back: the head, then pieces of the body, each flushed on its own. */
  class Response(private val out: OutputStream, val socket: Socket) {
    private var headSent = false

    fun head(status: Int = 200, type: String = "application/x-ndjson") {
      headSent = true
      out.write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
      out.flush()
    }

    fun write(text: String) {
      if (!headSent) head()
      val bytes = text.toByteArray()
      if (bytes.isEmpty()) return
      out.write("${Integer.toHexString(bytes.size)}\r\n".toByteArray())
      out.write(bytes)
      out.write("\r\n".toByteArray())
      out.flush()
    }

    fun end() {
      if (!headSent) head()
      out.write("0\r\n\r\n".toByteArray())
      out.flush()
    }
  }

  val requests = CopyOnWriteArrayList<Request>()
  /** Counted down when a client closed its connection while the server was still writing. */
  val hungUp = CountDownLatch(1)
  private val socket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
  val url = "http://127.0.0.1:${socket.localPort}/"

  private val acceptor = thread(isDaemon = true) {
    while (!socket.isClosed) {
      val client = runCatching { socket.accept() }.getOrNull() ?: break
      thread(isDaemon = true) {
        client.use {
          val input = BufferedInputStream(it.getInputStream())
          requests += read(input)
          try {
            Response(it.getOutputStream(), it).answer()
          } catch (e: java.io.IOException) {
            hungUp.countDown()
          }
        }
      }
    }
  }

  private fun read(input: InputStream): Request {
    fun line(): String {
      val b = StringBuilder()
      while (true) {
        val c = input.read()
        if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r')
        b.append(c.toChar())
      }
    }
    val first = line()
    val headers = generateSequence { line().takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
    val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
    var read = 0
    while (read < body.size) read += input.read(body, read, body.size - read).also { check(it >= 0) }
    return Request(first, headers, body.decodeToString())
  }

  override fun close() {
    socket.close()
    acceptor.join(1000)
  }
}

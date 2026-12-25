package app.coco.core.push.socket

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoHttp
import app.coco.core.network.webSocketUrl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class PushConnectionTest {
  /** A socket the test plays the server of. */
  private class FakeWire(private val answersPings: Boolean = true) : PushWire {
    val sent = mutableListOf<String>()
    val incoming = Channel<String>(Channel.UNLIMITED)
    var code: Int? = null

    override suspend fun send(text: String) {
      sent += text
      if (text == "ping" && answersPings) incoming.trySend("pong")
    }

    override suspend fun receive(): String? = incoming.receiveCatching().getOrNull()

    fun close(code: Int?) {
      this.code = code
      incoming.close()
    }
  }

  private val kv = MemoryKeyValueStore()
  private val network = MutableStateFlow<Long?>(1)
  private val handled = mutableListOf<Map<String, String>>()
  private val dialled = mutableListOf<Long>()
  private var wires = ArrayDeque<() -> FakeWire>()
  private var unknown = 0
  private val open = mutableListOf<FakeWire>()

  private fun TestScope.connection() = PushConnection(
    dialer = { use ->
      dialled += currentTime
      val wire = (wires.removeFirstOrNull() ?: { FakeWire() })()
      open += wire
      use(wire)
      wire.code
    },
    network = network,
    seen = SeenIds(kv),
    onUnknown = { unknown++ },
    handle = { handled += it },
  )

  private fun frame(id: String, text: String = "hi") = """{"id":"$id","data":{"kind":"sync","app":"sms","x":"$text"}}"""

  @Test fun aMessage_isHandledOnce_andAcknowledgedEveryTime() = runTest {
    val c = connection()
    val job = launch { c.run() }
    runCurrent()
    assertEquals(PushLink.Connected, c.link.value)
    open[0].incoming.trySend(frame("m1"))
    open[0].incoming.trySend(frame("m1")) // the ack got lost
    open[0].incoming.trySend("""{"something":"newer"}""")
    open[0].incoming.trySend(frame("m2"))
    runCurrent()
    assertEquals(2, handled.size)
    assertEquals(listOf("""{"ack":"m1"}""", """{"ack":"m1"}""", """{"ack":"m2"}"""), open[0].sent)
    job.cancel()
  }

  @Test fun aMessageHandledBeforeARestart_isOnlyAcknowledged() = runTest {
    SeenIds(kv).add("m1")
    val job = launch { connection().run() }
    runCurrent()
    open[0].incoming.trySend(frame("m1"))
    runCurrent()
    assertTrue(handled.isEmpty())
    assertEquals(listOf("""{"ack":"m1"}"""), open[0].sent)
    job.cancel()
  }

  @Test fun closed4001_endsForGood() = runTest {
    val job = launch { connection().run() }
    runCurrent()
    open[0].close(PushConnection.CLOSE_DROPPED)
    runCurrent()
    assertTrue(job.isCompleted)
    assertEquals(1, dialled.size)
  }

  @Test fun failures_backOff_andACheckTriesAtOnce() = runTest {
    repeat(3) { wires += { throw IOException("refused") } }
    val c = connection()
    val job = launch { c.run() }
    advanceTimeBy(3_500)
    assertEquals(listOf(0L, 1_000L, 3_000L), dialled)
    assertEquals(PushLink.ServerUnreachable, c.link.value)
    c.check()
    runCurrent()
    assertEquals(4, dialled.size)
    assertEquals(PushLink.Connected, c.link.value)
    job.cancel()
  }

  @Test fun aSocketCancelledFromInside_isJustAnotherFailure() = runTest {
    wires += { throw CancellationException("Channel was cancelled") }
    val job = launch { connection().run() }
    advanceTimeBy(1_100)
    assertEquals(2, dialled.size)
    job.cancel()
  }

  @Test fun aServerThatForgotThisPhone_isToldOnce_andTriedAgain() = runTest {
    repeat(2) { wires += { throw ApiException(409, "push_not_registered", "") } }
    val c = connection()
    val job = launch { c.run() }
    runCurrent()
    assertEquals(1, unknown)
    c.check() // registered again
    runCurrent()
    assertEquals(1, unknown)
    c.check()
    runCurrent()
    assertEquals(PushLink.Connected, c.link.value)
    job.cancel()
  }

  /** The whole way from the server's answer to [PushConnection], over real HTTP: only that shows what a refusal looks like. */
  @Test fun aRefusedUpgrade_overRealHttp_registersAgain() {
    val body = """{"error":"push_not_registered"}"""
    ServerSocket(0).use { server ->
      thread(isDaemon = true) {
        runCatching {
          server.accept().use {
            it.getInputStream().bufferedReader().lineSequence().takeWhile(String::isNotEmpty).count()
            it.getOutputStream().write("HTTP/1.1 409 Conflict\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
          }
        }
      }
      val url = "http://localhost:${server.localPort}"
      val told = CompletableDeferred<Unit>()
      val real = PushConnection(
        dialer = webSocketDialer(CocoHttp.client({ url }, websockets = true)) { webSocketUrl("$url/socket") },
        network = network,
        seen = SeenIds(kv),
        onUnknown = { told.complete(Unit) },
        handle = {},
      )
      runBlocking {
        val job = launch { real.run() }
        withTimeout(10_000) { told.await() }
        job.cancel()
      }
    }
  }

  @Test fun aSilentConnection_isReplaced() = runTest {
    wires += { FakeWire(answersPings = false) }
    val job = launch { connection().run() }
    advanceTimeBy(PushConnection.PING_EVERY_MS + 1)
    assertEquals(listOf("ping"), open[0].sent)
    advanceTimeBy(PushConnection.PONG_WITHIN_MS + 1_001)
    assertEquals(2, dialled.size)
    advanceTimeBy(10 * 60_000)
    assertEquals(2, dialled.size) // this one answers
    job.cancel()
  }

  @Test fun anotherNetwork_reconnectsAtOnce_andNoNetworkWaits() = runTest {
    val c = connection()
    val job = launch { c.run() }
    runCurrent()
    network.value = 2
    runCurrent()
    assertEquals(listOf(0L, 0L), dialled)
    network.value = null
    runCurrent()
    advanceTimeBy(60 * 60_000)
    assertEquals(PushLink.WaitingForNetwork, c.link.value)
    assertEquals(2, dialled.size)
    network.value = 3
    runCurrent()
    assertEquals(3, dialled.size)
    assertEquals(PushLink.Connected, c.link.value)
    job.cancel()
  }

  @Test fun retryDelays() {
    fun delay(failures: Int, code: Int? = null, error: Exception? = null) = PushConnection.retryDelay(failures, code, error)
    assertEquals(1_000L, delay(1))
    assertEquals(30_000L, delay(6))
    assertEquals(PushConnection.MAX_RETRY_MS, delay(9))
    // A newer socket of this phone took over: don't throw it out at once.
    assertEquals(30_000L, delay(1, code = PushConnection.CLOSE_REPLACED))
    assertEquals(PushConnection.MAX_RETRY_MS, delay(1, error = ApiException(403, "device_not_registered", "")))
    assertEquals(1_000L, delay(1, error = ApiException(503, null, "")))
  }
}

class SeenIdsTest {
  @Test fun keepsTheNewest_acrossStarts() {
    val kv = MemoryKeyValueStore()
    SeenIds(kv, max = 3).apply { listOf("a", "b,c", "d", "e").forEach(::add) }
    val again = SeenIds(kv, max = 3)
    assertFalse("a" in again)
    assertTrue("b,c" in again && "d" in again && "e" in again)
  }

  @Test fun frames() {
    assertEquals(PushFrame("7", mapOf("kind" to "sync")), PushFrame.parse("""{"id":"7","data":{"kind":"sync"}}"""))
    assertEquals(null, PushFrame.parse("pong"))
    assertEquals(null, PushFrame.parse("""{"id":"7"}"""))
    assertEquals("""{"ack":"7"}""", ackText("7"))
  }
}

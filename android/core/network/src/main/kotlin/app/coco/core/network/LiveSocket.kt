package app.coco.core.network

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A live text WebSocket as a Flow that keeps itself connected: collecting opens the socket, sends [ping] every
 * [pingEveryMs] (the servers answer "pong"), emits each text frame, and reconnects with [backoff] when the socket
 * closes, fails, or has died without a word: nothing arrives within [pongWithinMs] of a ping. The backoff starts over
 * once something arrived. Cancel the collector to disconnect. The client's bearer token goes on the upgrade request like
 * on any other call.
 */
fun HttpClient.liveTextFrames(
  url: () -> String,
  pingEveryMs: Long = 30_000,
  pongWithinMs: Long = 10_000,
  backoff: (failures: Int) -> Long = ::reconnectDelay,
  onState: (connected: Boolean) -> Unit = {},
): Flow<String> = channelFlow {
  var failures = 0
  while (true) {
    try {
      val out = this
      this@liveTextFrames.webSocket(urlString = webSocketUrl(url())) {
        val socket = this
        val arrived = Channel<Unit>(Channel.CONFLATED)
        onState(true)
        val pinger = socket.launch {
          while (true) {
            delay(pingEveryMs)
            arrived.tryReceive()
            socket.outgoing.send(Frame.Text("ping"))
            if (withTimeoutOrNull(pongWithinMs) { arrived.receive() } == null) socket.cancel("The connection is dead: no pong")
          }
        }
        try {
          for (frame in socket.incoming) {
            failures = 0
            arrived.trySend(Unit)
            if (frame is Frame.Text) out.send(frame.readText())
          }
        } finally {
          pinger.cancel()
        }
      }
    } catch (_: Exception) {
      // Closed, dead, refused or offline: back off and try again. A dying socket can end in a CancellationException of its
      // own; only the collector's cancelling ends this.
      if (!currentCoroutineContext().isActive) onState(false)
      currentCoroutineContext().ensureActive()
    }
    onState(false)
    delay(backoff(failures))
    failures++
  }
}

/** 1 s, 2 s, 4 s … up to 30 s. */
fun reconnectDelay(failures: Int): Long = minOf(30_000L, 1_000L shl minOf(failures, 5))

/** https://host/ws → wss://host/ws (and http → ws). */
fun webSocketUrl(url: String): String = when {
  url.startsWith("https://") -> "wss://" + url.removePrefix("https://")
  url.startsWith("http://") -> "ws://" + url.removePrefix("http://")
  else -> url
}

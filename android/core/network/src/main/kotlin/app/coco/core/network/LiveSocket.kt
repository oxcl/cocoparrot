package app.coco.core.network

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A live text WebSocket as a Flow that keeps itself connected: collecting opens the socket, sends [ping] every
 * [pingEveryMs] (the servers answer "pong"), emits each text frame, and reconnects with [backoff] when the socket
 * closes or fails (it resets once a connection opens). Cancel the collector to disconnect. The client's bearer token
 * goes on the upgrade request like on any other call.
 */
fun HttpClient.liveTextFrames(
  url: () -> String,
  ping: String? = "ping",
  pingEveryMs: Long = 30_000,
  backoff: (failures: Int) -> Long = ::reconnectDelay,
  onState: (connected: Boolean) -> Unit = {},
): Flow<String> = channelFlow {
  var failures = 0
  while (true) {
    try {
      val out = this
      this@liveTextFrames.webSocket(urlString = webSocketUrl(url())) {
        val socket = this
        failures = 0
        onState(true)
        val pinger = if (ping != null) socket.launch { while (isActive) { delay(pingEveryMs); socket.outgoing.send(Frame.Text(ping)) } } else null
        try {
          for (frame in socket.incoming) if (frame is Frame.Text) out.send(frame.readText())
        } finally {
          pinger?.cancel()
        }
      }
    } catch (e: CancellationException) {
      onState(false)
      throw e
    } catch (_: Exception) {
      // closed, refused or offline: back off and try again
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

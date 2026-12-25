package app.coco.core.push.socket

import app.coco.core.network.ApiException
import app.coco.core.network.reconnectDelay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** One open socket. */
interface PushWire {
  suspend fun send(text: String)

  /** The next text frame; null once the socket is closed. */
  suspend fun receive(): String?
}

/** Opens the socket, runs [use] on it and returns the close code the server gave, if any. Throws when it can't connect. */
fun interface PushDialer {
  suspend fun dial(use: suspend (PushWire) -> Unit): Int?
}

enum class PushLink { Connecting, Connected, WaitingForNetwork, ServerUnreachable }

/**
 * Keeps the push socket open (the wire contract is in docs/SHARED.md §5): connects, hands every new message to
 * [handle] and acknowledges it afterwards, notices a dead connection by its missing "pong", and connects again after a
 * network change or an error. No Android in here: [network] is the current network (null: none), [stayAwake] keeps the
 * phone from sleeping for that many milliseconds.
 */
class PushConnection(
  private val dialer: PushDialer,
  private val network: StateFlow<Long?>,
  private val seen: SeenIds,
  private val stayAwake: (Long) -> Unit = {},
  /** The server doesn't take this phone's connection because it isn't registered for one: register again. */
  private val onUnknown: () -> Unit = {},
  private val handle: suspend (Map<String, String>) -> Unit,
) {
  private val _link = MutableStateFlow(PushLink.Connecting)
  val link: StateFlow<PushLink> = _link.asStateFlow()

  private val checks = Channel<Unit>(Channel.CONFLATED)

  /** Check the connection now instead of at the next ping, or stop waiting and connect. */
  fun check() {
    checks.trySend(Unit)
  }

  /** Runs until the server ends this phone's registration (close 4001). */
  suspend fun run() {
    var failures = 0
    var registeredAgain = false // once until it worked, so that a server that keeps saying no isn't asked in a circle
    while (true) {
      if (network.value == null) {
        _link.value = PushLink.WaitingForNetwork
        network.first { it != null }
        failures = 0
      }
      if (failures == 0) _link.value = PushLink.Connecting
      stayAwake(CONNECT_MS)
      val at = network.value
      var heard = false
      var error: Exception? = null
      val code = try {
        dialer.dial { wire ->
          _link.value = PushLink.Connected
          registeredAgain = false
          talk(wire, at) { heard = true }
        }
      } catch (e: Exception) {
        // A closing socket can end in a CancellationException of its own; only this loop's own cancelling ends it.
        currentCoroutineContext().ensureActive()
        error = e
        null
      }
      if (code == CLOSE_DROPPED) return
      stayAwake(CONNECT_MS)
      if (error is NetworkChanged || network.value != at) {
        failures = 0
        continue
      }
      // A connection that worked starts over; one that is closed again at once counts as failing.
      if (heard) failures = 0
      failures++
      if ((error as? ApiException)?.code == "push_not_registered" && !registeredAgain) {
        registeredAgain = true
        onUnknown()
      }
      _link.value = if (network.value == null) PushLink.WaitingForNetwork else if (failures > 1) PushLink.ServerUnreachable else PushLink.Connecting
      withTimeoutOrNull(retryDelay(failures, code, error)) { checks.receive() }
    }
  }

  private suspend fun talk(wire: PushWire, at: Long?, onHeard: () -> Unit) = coroutineScope {
    val answers = Channel<Unit>(Channel.CONFLATED)
    val moved = launch {
      network.first { it != at }
      throw NetworkChanged()
    }
    val pinger = launch {
      while (true) {
        withTimeoutOrNull(PING_EVERY_MS) { checks.receive() }
        while (answers.tryReceive().isSuccess) Unit
        wire.send("ping")
        val alive = withTimeoutOrNull(PONG_WITHIN_MS) { answers.receive() } != null
        if (!alive) throw IOException("The connection is dead: no pong")
      }
    }
    while (true) {
      val text = wire.receive() ?: break
      answers.trySend(Unit) // whatever arrives shows that the connection is alive
      onHeard()
      PushFrame.parse(text)?.let { frame ->
        stayAwake(HANDLE_MS)
        if (frame.id !in seen) {
          handle(frame.data)
          seen.add(frame.id)
        }
        wire.send(ackText(frame.id))
      }
    }
    pinger.cancel()
    moved.cancel()
  }

  private class NetworkChanged : IOException("The network changed")

  companion object {
    /** Signed out, removed or disabled: don't come back until registered again. */
    const val CLOSE_DROPPED = 4001

    /** Another socket of this phone took over. */
    const val CLOSE_REPLACED = 4000

    /** Cloudflare drops a socket that is silent for a while. */
    const val PING_EVERY_MS = 55_000L
    const val PONG_WITHIN_MS = 20_000L
    const val MAX_RETRY_MS = 5 * 60_000L
    private const val CONNECT_MS = 20_000L
    private const val HANDLE_MS = 30_000L

    /** 1 s, 2 s, 4 s … 30 s, then up to 5 minutes; straight to that when the server refuses this phone. */
    fun retryDelay(failures: Int, code: Int?, error: Exception?): Long = when {
      error is ApiException && error.status in 400..499 -> MAX_RETRY_MS
      code == CLOSE_REPLACED -> maxOf(30_000L, reconnectDelay(failures))
      failures > 8 -> MAX_RETRY_MS
      else -> reconnectDelay(failures - 1)
    }
  }
}

package app.coco.messenger.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The screens in sight and how each one loads itself again. Nothing polls: a screen loads when it opens, when something
 * changed on this phone, and when the server says so ([refreshAll], from the live socket).
 */
class ShownScreens(private val changed: Flow<Unit>, private val retryMs: Long = 30_000) {
  private val screens = CopyOnWriteArraySet<suspend () -> Unit>()
  private val connected = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

  /**
   * Loads a screen now and whenever something changes, until cancelled. A [refresh] throws when it failed; it is then tried
   * again once the connection is back, or after a while.
   */
  suspend fun whileShown(refresh: suspend () -> Unit) {
    val asked = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
    screens += refresh
    try {
      coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) { changed.collect { asked.trySend(Unit) } }
        for (unused in asked) while (!succeeds(refresh)) withTimeoutOrNull(retryMs) { connected.first() }
      }
    } finally {
      screens -= refresh
    }
  }

  private suspend fun succeeds(refresh: suspend () -> Unit): Boolean = try {
    refresh()
    true
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    false // the screen shows it
  }

  /** Loads everything in sight again; throws when one couldn't. */
  suspend fun refreshAll(): Unit = coroutineScope { screens.map { async { it() } }.awaitAll() }

  /** The live socket is open again: what failed to load meanwhile is tried at once. */
  fun connected() {
    connected.tryEmit(Unit)
  }
}

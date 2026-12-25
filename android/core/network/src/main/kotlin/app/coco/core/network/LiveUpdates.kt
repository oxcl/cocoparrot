package app.coco.core.network

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The phone's end of live updates (docs/SHARED.md §13): keeps a socket to the app's live route open while [run] runs, and
 * calls its `update` when something changed since the last one, whether that came over the socket or was missed while it
 * was closed. Keep one per server and sign-in for as long as the app lives, and run it while the app is on screen: in the
 * background the sync push does the same.
 */
class LiveUpdates(private val frames: Flow<String>) {
  constructor(http: HttpClient, url: () -> String, onState: (connected: Boolean) -> Unit = {}) : this(http.liveTextFrames(url, onState = onState))

  /** The latest change there is, and the latest one that [run]'s update has been through. Nothing yet: the first connection updates everything. */
  private var heard = 0L
  private var known = 0L
  private var all = false
  private val topics = linkedSetOf<String>()

  /**
   * Until cancelled. `update` gets what changed, or null when it may be anything; one runs at a time, and one that throws
   * is asked for again at the next pong.
   */
  suspend fun run(update: suspend (topics: Set<String>?) -> Unit): Unit = coroutineScope {
    val news = Channel<Unit>(Channel.CONFLATED)
    launch {
      for (unused in news) {
        delay(GATHER_MS) // changes this close together get one update
        val target = heard
        if (target <= known) continue
        val about = if (all) null else topics.toSet()
        all = false
        topics.clear()
        try {
          update(about)
          known = target
        } catch (e: Exception) {
          all = true
          if (e is CancellationException) throw e
        }
      }
    }
    frames.collect { text ->
      hear(text)
      if (heard > known) news.trySend(Unit)
    }
  }

  private fun hear(text: String) {
    if (text.startsWith(PONG)) return hear(text.removePrefix(PONG).toLongOrNull() ?: return, null, emptyList())
    runCatching {
      val o = CocoJson.parseToJsonElement(text).jsonObject
      hear(o.getValue("rev").jsonPrimitive.long, o["after"]?.jsonPrimitive?.long, o["topics"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content })
    }
  }

  private fun hear(rev: Long, after: Long?, about: List<String>) {
    if (rev <= heard) return
    if (after != null && after <= heard && about.isNotEmpty()) topics += about else all = true // something was missed, or it doesn't say what about
    heard = rev
  }

  private companion object {
    const val PONG = "pong:"
    const val GATHER_MS = 80L
  }
}

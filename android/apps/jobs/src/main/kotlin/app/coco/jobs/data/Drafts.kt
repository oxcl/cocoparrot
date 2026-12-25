package app.coco.jobs.data

import app.coco.core.network.CocoJson
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/** What the owner wrote so far. [entryId] is the entry it will be kept with; null: about the owner in general. */
@Serializable
data class DraftText(val text: String = "", val entryId: String? = null)

data class DraftState(val written: DraftText, val sending: Boolean = false) {
  val unsaved: Boolean get() = written.text.isNotBlank()
  val ready: Boolean get() = unsaved && !sending
}

/**
 * What the owner writes for one to-do of Today. It is a file as it grows and stays until it was sent, so nothing is
 * lost when the phone is offline, the card is closed or the app is killed.
 */
class Draft(private val file: File, startEntryId: String?) {
  private val empty = DraftText(entryId = startEntryId)

  /** What was sent last, for [restore]. */
  private var sent: DraftText? = null
  private val _state = MutableStateFlow(
    DraftState(runCatching { CocoJson.decodeFromString(DraftText.serializer(), file.readText()) }.getOrNull() ?: empty),
  )
  val state: StateFlow<DraftState> = _state.asStateFlow()

  fun edit(text: String) = remember(_state.value.written.copy(text = text))

  fun keepWith(entryId: String?) = remember(_state.value.written.copy(entryId = entryId))

  /** Sends the text with [send] and starts afresh. When that fails the text stays, and what went wrong is thrown. */
  suspend fun send(send: suspend (text: String) -> Change): Change {
    val state = _state.value
    check(state.ready) { "There is no text to send" }
    _state.update { it.copy(sending = true) }
    var done = false
    try {
      return send(state.written.text.trim()).also { done = true }
    } finally {
      if (done) {
        drop()
        sent = state.written
      } else _state.update { it.copy(sending = false) }
    }
  }

  /** Sending was undone: the text is back to be changed, unless something new was begun. */
  fun restore() {
    val before = sent ?: return
    if (!_state.value.unsaved) remember(before)
  }

  fun drop() {
    file.delete()
    sent = null
    _state.value = DraftState(empty)
  }

  private fun remember(written: DraftText) {
    _state.update { it.copy(written = written) }
    // Written beside and renamed, so a half-written draft never replaces a whole one.
    file.parentFile?.mkdirs()
    val next = File("${file.path}.tmp")
    next.writeText(CocoJson.encodeToString(DraftText.serializer(), written))
    next.renameTo(file)
  }
}

/** The drafts of the app, one for each to-do that asks for the owner's words. */
class Drafts(private val dir: File) {
  private val open = HashMap<String, Draft>()

  /** For a question, [entryId] is where its answer is kept unless the owner chooses otherwise. */
  @Synchronized
  fun forItem(itemId: String, entryId: String?): Draft = open.getOrPut(itemId) { Draft(File(dir, "$itemId.json"), entryId) }

  /** Signing out on purpose: what isn't sent goes too. */
  @Synchronized
  fun clear() {
    open.values.forEach { it.drop() }
    open.clear()
    dir.deleteRecursively()
  }
}

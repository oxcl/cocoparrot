package app.coco.jobs.data

import app.coco.core.network.CocoJson
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the owner wrote so far. */
data class DraftState(val text: String = "", val sending: Boolean = false) {
  val unsaved: Boolean get() = text.isNotBlank()
  val ready: Boolean get() = unsaved && !sending
}

/**
 * What the owner writes for one to-do of Today. It is a file as it grows and stays until it was sent, so nothing is
 * lost when the phone is offline, the card is closed or the app is killed.
 */
class Draft(private val file: File) {
  /** What was sent last, for [restore]. */
  private var sent: String? = null
  private val _state = MutableStateFlow(
    DraftState(runCatching { CocoJson.decodeFromString(TextBody.serializer(), file.readText()).text }.getOrDefault("")),
  )
  val state: StateFlow<DraftState> = _state.asStateFlow()

  /** Sends the text with [send] and starts afresh. When that fails the text stays, and what went wrong is thrown. */
  suspend fun send(send: suspend (text: String) -> Change): Change {
    val state = _state.value
    check(state.ready) { "There is no text to send" }
    _state.update { it.copy(sending = true) }
    var done = false
    try {
      return send(state.text.trim()).also { done = true }
    } finally {
      if (done) {
        drop()
        sent = state.text
      } else _state.update { it.copy(sending = false) }
    }
  }

  /** Sending was undone: the text is back to be changed, unless something new was begun. */
  fun restore() {
    val before = sent ?: return
    if (!_state.value.unsaved) edit(before)
  }

  fun drop() {
    file.delete()
    sent = null
    _state.value = DraftState()
  }

  fun edit(text: String) {
    _state.update { it.copy(text = text) }
    // Written beside and renamed, so a half-written draft never replaces a whole one.
    file.parentFile?.mkdirs()
    val next = File("${file.path}.tmp")
    next.writeText(CocoJson.encodeToString(TextBody.serializer(), TextBody(text)))
    next.renameTo(file)
  }
}

/** The drafts of the app, one for each to-do that asks for the owner's words. */
class Drafts(private val dir: File) {
  private val open = HashMap<String, Draft>()

  @Synchronized
  fun forItem(itemId: String): Draft = open.getOrPut(itemId) { Draft(File(dir, "$itemId.json")) }

  /** Whether any holds a text that wasn't sent. Reads files. */
  fun unsaved(): Boolean = dir.listFiles().orEmpty().any { it.extension == "json" && forItem(it.nameWithoutExtension).state.value.unsaved }

  /** Signing out on purpose: what isn't sent goes too. */
  @Synchronized
  fun clear() {
    open.values.forEach { it.drop() }
    open.clear()
    dir.deleteRecursively()
  }
}

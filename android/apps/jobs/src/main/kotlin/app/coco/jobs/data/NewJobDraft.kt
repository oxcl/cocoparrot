package app.coco.jobs.data

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** A job that is about to be added. [id] is the one it gets, the same on every try, so a retry never adds it twice. */
@Serializable
data class DraftJob(
  val id: String,
  val text: String = "",
  /** It goes in as the web address in the text, not as the text of the ad. */
  val asLink: Boolean = false,
  /** What the page is called, when the app that shared it said so. */
  val title: String = "",
) {
  /** What is sent, or null while there is nothing to send. */
  fun ready(): NewJob? = if (asLink) sharedAddress(text)?.let { NewJob(id, url = it) } else text.trim().ifEmpty { null }?.let { NewJob(id, posting = it) }
}

/**
 * The job being added, typed or shared from another app. It is written down in [kv], so what was shared while signed out,
 * or just before the app was killed, still waits for the owner's answer.
 */
class NewJobDraft(private val kv: KeyValueStore) {
  private val _state = MutableStateFlow(kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString(DraftJob.serializer(), it) }.getOrNull() })

  /** Null when no job is being added. */
  val state: StateFlow<DraftJob?> = _state.asStateFlow()

  /** Starts over with [text]; what it is (an address, or the ad itself) is worked out from it. */
  fun start(text: String = "", title: String = "") = set(DraftJob(newId(), text, isLink(text), title.trim().take(TITLE_MAX)))

  /** The text was changed. A new id, because a try before may have added the old text already. */
  fun edit(text: String) {
    val now = _state.value ?: return start(text)
    // How it goes in follows the text, unless the owner chose otherwise.
    val chosen = now.asLink != isLink(now.text)
    set(now.copy(id = newId(), text = text, asLink = if (chosen) now.asLink else isLink(text)))
  }

  fun sendAs(link: Boolean) {
    _state.value?.let { set(it.copy(id = newId(), asLink = link)) }
  }

  fun clear() = set(null)

  private fun set(draft: DraftJob?) {
    _state.value = draft
    kv.putString(KEY, draft?.let { CocoJson.encodeToString(DraftJob.serializer(), it) })
  }

  private companion object {
    const val KEY = "newJob"
    const val TITLE_MAX = 300
  }
}

private val ADDRESS = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)

/** With more words than this around its address, a text is the ad itself, not a link somebody shared. */
private const val WORDS_AROUND = 300

/** The only web address in [text] (punctuation after it isn't part of it), or null when it holds none or several. */
fun sharedAddress(text: String): String? {
  val found = ADDRESS.findAll(text).map { m ->
    val address = m.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '”', '’', '»')
    // "(see https://example.org/a)" ends before the bracket, "https://example.org/a_(b)" doesn't.
    if (address.endsWith(')') && '(' !in address) address.trimEnd(')') else address
  }.distinct().toList()
  return found.singleOrNull() ?: text.trim().takeIf { found.isEmpty() && it.none(Char::isWhitespace) && '.' in it && '@' !in it && it.length > 3 }?.let { "https://$it" }
}

/** Whether [text] is a link with at most a few words around it ("Look at this job: https://…"). */
fun isLink(text: String): Boolean = sharedAddress(text)?.let { text.length - it.length <= WORDS_AROUND } ?: false

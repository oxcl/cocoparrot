package app.coco.core.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.coco.core.common.TextCleanup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something translated as a whole with its formatting kept, a mail: its [subject] and its body as [html] or as plain [text]. */
data class Document(val subject: String? = null, val html: String? = null, val text: String? = null) {
  init {
    require(html == null || text == null) { "A document is HTML or plain text, not both" }
  }

  val isBlank get() = listOf(subject, html, text).all { it.isNullOrBlank() }

  /** What tells the language it is written in. What it quotes of an earlier mail doesn't count. */
  fun words(): List<String> {
    val body = html?.let { h ->
      TextCleanup.htmlToText(h, quotes = false, max = MAX_DETECT_TEXT).takeIf(::says) ?: TextCleanup.htmlToText(h, max = MAX_DETECT_TEXT)
    } ?: text?.take(MAX_DETECT_TEXT)?.let { t -> withoutQuotes(t).takeIf(::says) ?: t }
    return listOfNotNull(subject, body)
  }

  private fun says(text: String) = text.count { it.isLetter() } >= MIN_OWN_LETTERS

  /** [t] without "> " lines, the "On … wrote:" line above them, and everything after "Original Message". */
  private fun withoutQuotes(t: String): String {
    val lines = t.lineSequence().takeWhile { !ORIGINAL_MESSAGE.containsMatchIn(it) }.toList()
    return lines.filterIndexed { i, line ->
      val quote = line.trimStart().startsWith(">")
      val attribution = line.trimEnd().endsWith(":") && lines.drop(i + 1).firstOrNull { it.isNotBlank() }?.trimStart()?.startsWith(">") == true
      !quote && !attribution
    }.joinToString("\n")
  }

  private companion object {
    /** Enough to tell a language. */
    const val MAX_DETECT_TEXT = 20_000

    /** Fewer letters than this around a quote ("ok, Ana") say less than the quote itself. */
    const val MIN_OWN_LETTERS = 12
    val ORIGINAL_MESSAGE = Regex("^\\s*-{2,}\\s*Original Message\\s*-{2,}", RegexOption.IGNORE_CASE)
  }
}

/**
 * The [Translation] of one [Document]: subject and body go to the server together, and the body comes back with its
 * layout, links and images as they were. The screen gives it the document with [update] and shows [shown] instead of
 * the original while there is one.
 */
class DocumentTranslation(
  private val client: TranslateClient,
  prefs: TranslationPrefs,
  scope: CoroutineScope,
  contactKey: String?,
) : Translation(prefs, scope, contactKey) {
  private var document: Document? by mutableStateOf(null)

  /** The answer, with the document it belongs to. */
  private var answer: Pair<Document, DocumentTranslated>? by mutableStateOf(null)

  /** The translation while the screen shows it, else null (show the original). */
  val shown: DocumentTranslated? get() = if (showing) current() else null

  override val truncated get() = current()?.truncated == true

  /** The document on the screen; call when it is loaded, when it changes and when the screen comes back. */
  suspend fun update(doc: Document) {
    if (doc.isBlank) return
    val (words, lang) = withContext(Dispatchers.Default) { doc.words().let { it to client.knownLanguage(it, settings.target) } }
    document = doc
    decide(lang) { client.language(words, it) }
  }

  /** Translates the document again, skipping every cache (the server's too); the old translation stays until the new one is here. */
  fun retranslate() {
    val doc = document ?: return
    work(quiet = phase is TranslationPhase.Translated) { ask(doc, it, fresh = true) }
  }

  override val answered get() = current() != null

  override fun missing() = document != null && current() == null

  override suspend fun fetch(target: String) = document?.let { ask(it, target, fresh = false) }

  override fun forget() {
    answer = null
  }

  private fun current() = answer?.takeIf { it.first == document }?.second

  private suspend fun ask(doc: Document, target: String, fresh: Boolean): String {
    val result = client.document(doc, target, fresh)
    answer = doc to result
    return result.from
  }

  companion object {
    /**
     * [doc] translated because an "Always translate" rule matches [contactKey] or its language; null when none does or
     * translating failed. For places without a bar (Peek, opened from a notification).
     */
    suspend fun automatic(client: TranslateClient, prefs: TranslationPrefs, contactKey: String?, doc: Document): DocumentTranslated? {
      if (doc.isBlank) return null
      val settings = prefs.settings.value
      val lang = withContext(Dispatchers.Default) {
        val words = doc.words()
        if (settings.languageMatters(contactKey, bar = false)) orNull { client.language(words, settings.target) }
        else LanguageDetector.dominant(words)
      }
      return if (settings.autoTranslates(lang, contactKey)) orNull { client.document(doc, settings.target) } else null
    }
  }
}

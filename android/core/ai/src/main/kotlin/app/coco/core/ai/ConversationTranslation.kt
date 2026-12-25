package app.coco.core.ai

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The [Translation] of a conversation's incoming messages: many separate texts, more arriving while it is open. All of
 * them ([update]) say which language it is in (the server is asked only when the phone can't tell); only those on the screen ([show]) are translated,
 * the others when they are scrolled to. Pressing Translate is remembered for the conversation, as an "always" rule for
 * its contact: it opens translated from then on, and its notifications are translated, until Show original. The screen draws [TranslateBar] and shows [translated] texts.
 */
class ConversationTranslation(
  private val client: TranslateClient,
  private val prefs: TranslationPrefs,
  private val sent: SentTranslations,
  private val scope: CoroutineScope,
  private val contact: String,
) : Translation(prefs, scope, contact) {
  private val answers = mutableStateMapOf<String, String>()
  private var texts: List<String> = emptyList()

  /** The texts on the screen; null until it has been laid out. */
  private var visible: List<String>? = null

  /** Wakes [fetch]: other texts are on the screen, or an answer came. */
  private val changed = Channel<Unit>(Channel.CONFLATED)

  /** The translation of [text] while this screen shows translations, else null (show the original). */
  fun translated(text: String): String? = if (showing) answer(text) else null

  private fun answer(text: String): String? = answers[text] ?: client.known(text, settings.target)?.text

  /** All of the conversation's texts; call whenever they change. */
  fun update(newTexts: List<String>) {
    texts = newTexts.filter { it.isNotBlank() }
    val all = texts
    if (all.isNotEmpty()) decide(client.knownLanguage(all, settings.target)) { client.language(all, it) }
  }

  /**
   * Shows the translations this phone has at once, when the conversation opens ([texts], its newest last): for
   * its first frame, before [update] and [show]. Asks for nothing.
   */
  fun open(texts: List<String>) {
    if (phase !is TranslationPhase.Idle || visible != null) return
    this.texts = texts.filter { it.isNotBlank() }
    if (this.texts.isNotEmpty() && !missing()) decide(client.knownLanguage(this.texts, settings.target))
  }

  /** What is on the screen now, the most wanted first: these are translated, if this conversation is. */
  fun show(onScreen: List<String>) {
    visible = onScreen.filter { it.isNotBlank() }.distinct()
    changed.trySend(Unit)
    more()
  }

  override fun translate() {
    prefs.setContact(contact, Rule.Always)
    super.translate()
  }

  override fun showOriginal() {
    prefs.setContact(contact, null)
    prefs.setSending(contact, null)
    super.showOriginal()
  }

  /** "Never translate Armenian", chosen here, holds here too, although Translate was pressed before. */
  override fun setLanguageRule(rule: Rule?) {
    if (rule == Rule.Never) prefs.setContact(contact, null)
    super.setLanguageRule(rule)
  }

  /** Translates [subset] again, skipping every cache (the server's too), and shows the new answers. */
  fun retranslate(subset: List<String>) {
    val wanted = subset.filter { it.isNotBlank() }.distinct()
    if (wanted.isNotEmpty()) work(quiet = phase is TranslationPhase.Translated) { ask(wanted, it, fresh = true) }
  }

  /** The message being sent, while it is translated or asked about; null otherwise. */
  var outgoing: Outgoing? by mutableStateOf(null)
    private set

  private var deliver: (String) -> Unit = {}
  private var sending: Job? = null

  /** What was remembered about sending here; null: it is asked every time. */
  val sendChoice: SendChoice? get() = settings.sending[contact]

  /** What one typed for one's own message [body], while translations are shown; null when it went out as typed. */
  fun typedFor(body: String): String? = if (showing) sent.typedFor(body) else null

  /**
   * Sends [typed] through [deliver]: in a translated conversation in the language of the conversation, after asking
   * ([SendDialog]) unless the answer was remembered; elsewhere as it is. Until [deliver] is called nothing was sent, and
   * the screen keeps the text in its field.
   */
  fun send(typed: String, deliver: (String) -> Unit) {
    if (outgoing != null) return
    val into = sourceLanguage
    val choice = sendChoice
    if (!showing || into == null || !worthTranslating(typed, into, settings.target) || (choice != null && choice.into == null)) return deliver(typed)
    this.deliver = deliver
    prepare(Outgoing(typed, into, asks = choice == null))
  }

  fun retrySending() {
    outgoing?.let { prepare(it.copy(error = null)) }
  }

  fun sendTranslated(remember: Boolean) {
    val out = outgoing ?: return
    val text = out.translation ?: return
    if (remember) prefs.setSending(contact, SendChoice(out.into))
    sent.remember(text, out.typed)
    finish(text)
  }

  fun sendAsTyped(remember: Boolean) {
    val out = outgoing ?: return
    if (remember) prefs.setSending(contact, SendChoice(null))
    finish(out.typed)
  }

  fun cancelSending() {
    sending?.cancel()
    outgoing = null
  }

  /** Asks again from the next message on. */
  fun forgetSendChoice() = prefs.setSending(contact, null)

  private fun finish(text: String) {
    cancelSending()
    deliver(text)
  }

  private fun prepare(out: Outgoing) {
    outgoing = out
    sending = scope.launch {
      try {
        val text = client.translate(listOf(out.typed), out.into).single().text.trim()
        check(text.isNotEmpty()) { "the translation came back empty" }
        when {
          text == out.typed -> finish(text) // a name, "OK": nothing to choose from
          out.asks -> outgoing = out.copy(translation = text)
          else -> {
            outgoing = out.copy(translation = text)
            sendTranslated(remember = false)
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        outgoing = out.copy(error = problem(e), asks = true) // even if it is never asked: it can't go out like this
      }
    }
  }

  override val answered get() = texts.any { answer(it) != null }

  /** Before the screen was laid out: the newest messages, which it will show. */
  override fun missing() = (visible ?: texts.takeLast(FIRST_SCREEN)).any { answer(it) == null }

  override fun answeredFrom() = texts.asReversed().firstNotNullOfOrNull { client.known(it, settings.target) }?.from

  /**
   * Asks for what is on the screen in small requests side by side, so that each answer shows as soon as it is there.
   * What is scrolled to meanwhile is asked for at once too, and what was scrolled past before that never is.
   */
  override suspend fun fetch(target: String): String? = coroutineScope {
    val asking = HashSet<String>()
    var from: String? = null
    while (true) {
      val next = visible.orEmpty().filter { answer(it) == null && it !in asking }
      asking += next
      for (few in next.chunked(TEXTS_AT_ONCE)) launch {
        val language = ask(few, target, fresh = false)
        if (from == null) from = language
        asking -= few.toSet()
        changed.trySend(Unit)
      }
      if (visible != null && asking.isEmpty()) break
      changed.receive()
    }
    from
  }

  override fun forget() = answers.clear()

  private suspend fun ask(wanted: List<String>, target: String, fresh: Boolean): String? {
    val result = client.translate(wanted, target, fresh)
    wanted.forEachIndexed { i, t -> answers[t] = result[i].text }
    return TranslateClient.mostly(wanted, result)
  }

  private companion object {
    const val TEXTS_AT_ONCE = 4
    const val FIRST_SCREEN = 6
  }
}

/** The [ConversationTranslation] of this screen, kept while [contactKey] stays the same; [received] are the other side's messages. */
@Composable
fun rememberConversationTranslation(client: TranslateClient, prefs: TranslationPrefs, sent: SentTranslations, contactKey: String, received: List<String>): ConversationTranslation {
  val scope = rememberCoroutineScope()
  val translation = remember(client, prefs, contactKey) { ConversationTranslation(client, prefs, sent, scope, contactKey) }
  remember(translation, received) { received.also(translation::open) }
  LaunchedEffect(translation, received) { translation.update(received) }
  return translation
}

/** A message in the order of its list: the [key] of its item and the [text] to translate, null for one's own. */
data class TranslatableRow(val key: Any, val text: String?)

/**
 * Tells [translation] which of the [rows] are on the screen of [list], and [AHEAD] more on both sides, once scrolling
 * rests on them for a moment: what flies past isn't translated.
 */
@Composable
fun TranslateWhatShows(translation: ConversationTranslation, list: LazyListState, rows: List<TranslatableRow>) {
  LaunchedEffect(translation, list, rows) {
    var first = true
    snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key } }.distinctUntilChanged().collectLatest { keys ->
      if (keys.isEmpty()) return@collectLatest
      if (!first) delay(REST_MS)
      first = false
      translation.show(wanted(rows, keys.toSet()))
    }
  }
}

private const val AHEAD = 2
private const val REST_MS = 150L

/** The texts of the rows on the screen, then those just outside it. */
internal fun wanted(rows: List<TranslatableRow>, onScreen: Set<Any>): List<String> {
  val from = rows.indexOfFirst { it.key in onScreen }
  if (from < 0) return emptyList()
  val to = rows.indexOfLast { it.key in onScreen }
  val near = (to + 1..to + AHEAD) + (from - AHEAD until from)
  return ((from..to) + near).mapNotNull { rows.getOrNull(it)?.text }
}

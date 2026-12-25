package app.coco.core.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Where the translate bar of one conversation or mail stands. `lang` is the language translated from; null while only
 * the server can tell it (from a contact that is always translated, whose texts aren't asked about first).
 */
sealed interface TranslationPhase {
  /** No bar. */
  data object Idle : TranslationPhase

  /** "Translate this from [lang]?" */
  data class Offer(val lang: String) : TranslationPhase

  data class Working(val lang: String?) : TranslationPhase

  data class Translated(val lang: String?) : TranslationPhase

  /** What was translated before stays on screen. */
  data class Failed(val lang: String?, val message: String) : TranslationPhase
}

/**
 * How translating one screen behaves, whatever is on it: a chat ([ConversationTranslation]) or a whole mail
 * ([DocumentTranslation]). It decides from the [TranslationPrefs] rules whether to ask, translate at once or stay
 * quiet, and holds what [TranslateBar] and [TranslatingPill] draw. The subclass knows the texts: it calls [decide]
 * when they change, says whether answers are [missing] and [fetch]es them.
 *
 * [contactKey] is who the texts are from, for contact rules (messenger "sms:<number key>", mail "mail:<address>");
 * null when nobody can be named.
 */
abstract class Translation internal constructor(
  private val prefs: TranslationPrefs,
  private val scope: CoroutineScope,
  val contactKey: String?,
) {
  var phase: TranslationPhase by mutableStateOf(TranslationPhase.Idle)
    private set

  /** Translating right now (the first time, new messages, a retranslation): the screen shows its small pill. */
  var busy: Boolean by mutableStateOf(false)
    private set

  /** The language the texts are in, once known. Rules are about this one. */
  var sourceLanguage: String? by mutableStateOf(null)
    private set

  /** Only the beginning was translated: the text is longer than the server takes. */
  open val truncated: Boolean get() = false

  /** There is a translation to show, even if a later attempt failed. */
  abstract val answered: Boolean

  val settings get() = prefs.settings.value

  private var job: Job? = null

  /** Asking the server which language this is. */
  private var identifying: Job? = null

  /** The language the answers are in: another one chosen in settings makes them useless. */
  private var answeredIn: String? = null

  /** What Retry does after a failure. */
  private var lastRun: () -> Unit = {}

  /** The user closed the bar or went back to the original: don't offer or translate again on this screen. */
  private var declined = false

  /** The screen shows the answers there are, instead of the originals. */
  protected val showing: Boolean
    get() = phase.let { it is TranslationPhase.Translated || it is TranslationPhase.Working || it is TranslationPhase.Failed }

  /** Something on the screen has no answer yet. */
  protected abstract fun missing(): Boolean

  /** The language of the texts whose answers are here already, once nothing is [missing]. */
  protected open fun answeredFrom(): String? = null

  /** Gets the missing answers in [target]; returns the language the server saw. */
  protected abstract suspend fun fetch(target: String): String?

  /** Drops every answer. */
  protected abstract fun forget()

  /**
   * [decide], and when the phone can't tell the language ([lang] null) but it matters, again once [identify] has asked
   * the server. That happens quietly: nobody asked for it, and if it fails there is just no bar.
   */
  protected fun decide(lang: String?, identify: suspend (target: String) -> String?) {
    identifying?.cancel()
    decide(lang)
    if (sourceLanguage != null || declined || phase !is TranslationPhase.Idle || !settings.languageMatters(contactKey, bar = true)) return
    identifying = scope.launch {
      val found = orNull { identify(settings.target) } ?: return@launch
      if (phase is TranslationPhase.Idle && !declined) decide(found)
    }
  }

  /** The texts changed (or the screen came back, perhaps with other settings); [lang] is their language, null if unsure. */
  protected fun decide(lang: String?) {
    if (lang != null) sourceLanguage = lang
    val source = sourceLanguage
    val now = phase
    when {
      source != null && source == settings.target -> {
        stop()
        forget()
        phase = TranslationPhase.Idle
      }
      // Another language was chosen in settings meanwhile: also what is being translated is for the old one.
      showing && answeredIn != settings.target -> run()
      now is TranslationPhase.Translated -> more()
      showing -> {}
      else -> if (!declined) when (settings.decide(source, contactKey)) {
        Decision.Hidden -> phase = TranslationPhase.Idle
        Decision.Offer -> phase = TranslationPhase.Offer(source!!)
        Decision.Auto -> run()
      }
    }
  }

  /** Something new wants an answer while translated. What is already being asked goes on: it was paid for. */
  protected fun more() {
    if (phase is TranslationPhase.Translated && !busy && missing()) run(quiet = true)
  }

  /** The bar's Translate button. */
  open fun translate() = run()

  /** After a failure: the same again. */
  fun retry() = lastRun()

  /** Back to the original, at once; the answers are kept, so translating again needs no server. */
  open fun showOriginal() {
    stop()
    declined = true
    phase = sourceLanguage?.let { TranslationPhase.Offer(it) } ?: TranslationPhase.Idle
  }

  /** Closes the bar for this screen. */
  fun dismiss() {
    stop()
    declined = true
    phase = TranslationPhase.Idle
  }

  open fun setLanguageRule(rule: Rule?) {
    prefs.setLanguage(sourceLanguage ?: return, rule)
    applyRule(rule)
  }

  fun setContactRule(rule: Rule?) {
    prefs.setContact(contactKey ?: return, rule)
    applyRule(rule)
  }

  fun languageRule(): Rule? = sourceLanguage?.let { settings.languages[it] }

  fun contactRule(): Rule? = contactKey?.let { settings.contacts[it] }

  /** Nothing is being translated any more, from this moment: a job cancelled before its first step never says so itself. */
  private fun stop() {
    job?.cancel()
    job = null
    busy = false
  }

  private fun applyRule(rule: Rule?) {
    when (rule) {
      Rule.Always -> run()
      Rule.Never -> dismiss()
      null -> {}
    }
  }

  private fun run(quiet: Boolean = false) {
    adopt(settings.target)
    if (missing()) return work(quiet) { if (missing()) fetch(it) else null }
    // Everything is here: no bar that says "Translating", not for a moment.
    stop()
    declined = false
    done(answeredFrom(), settings.target)
  }

  /** Answers in another language than [target] are of no use any more. */
  private fun adopt(target: String) {
    if (answeredIn != target) forget()
    answeredIn = target
  }

  private fun done(from: String?, target: String) {
    if (sourceLanguage == null) sourceLanguage = from
    phase = if (sourceLanguage == target) TranslationPhase.Idle else TranslationPhase.Translated(sourceLanguage)
  }

  /**
   * Runs [block] (given the target language; it returns the language the server saw) with [busy] on; [quiet] keeps
   * the bar as it is (new messages while translated). Then translates what arrived meanwhile.
   */
  protected fun work(quiet: Boolean, block: suspend (target: String) -> String?) {
    job?.cancel()
    declined = false
    lastRun = { work(quiet = false, block) }
    val target = settings.target
    adopt(target)
    if (!quiet) phase = TranslationPhase.Working(sourceLanguage)
    busy = true
    // Started only once [job] is set: with the answers at hand it is over before launch returns.
    val started = scope.launch(start = CoroutineStart.LAZY) {
      val me = coroutineContext[Job]
      try {
        val from = block(target)
        busy = false
        done(from, target)
        if (missing()) run(quiet = true)
      } catch (e: CancellationException) {
        if (job === me) busy = false // the screen is gone
        throw e
      } catch (e: Exception) {
        busy = false
        phase = TranslationPhase.Failed(sourceLanguage, problem(e))
      }
    }
    job = started
    started.start()
  }

  internal companion object {
    /** Why translating failed, in words that follow "Couldn't translate: ". */
    fun problem(e: Exception): String = when {
      e is ApiException && e.code == "ai_unavailable" -> "the translation service isn't answering, or its usage limit is reached"
      e is ApiException && e.status == 413 -> "the text is too long"
      e is ApiException -> e.message ?: "the server refused"
      e is IOException -> "the server can't be reached"
      else -> e.message ?: "something went wrong"
    }
  }
}

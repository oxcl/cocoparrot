package app.coco.core.ai

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A standing choice, like Chrome's "Always translate" and "Never translate" lists. No rule means: offer. */
@Serializable
enum class Rule { Always, Never }

/** How messages to a contact are sent, chosen once for all: translated [into] a language, or as typed (null). */
@Serializable
data class SendChoice(val into: String? = null)

/** What the translate bar does for one conversation or mail. */
enum class Decision {
  /** No bar. */
  Hidden,

  /** The bar asks "Translate?". */
  Offer,

  /** Translate at once; the bar says what happened. */
  Auto,
}

/**
 * How translation behaves on this phone: [offer] the bar at all, the [target] language, and the rules that skip the
 * question: per language ("always translate Armenian") and per contact ("never translate Mom"). [contacts] keys are
 * the app's own (messenger "sms:<number key>", mail "mail:<address>"). [sending] is how one's own messages go out to a
 * contact whose messages are translated; none means: ask.
 */
@Serializable
data class TranslationSettings(
  val offer: Boolean = true,
  val target: String = "en",
  val languages: Map<String, Rule> = emptyMap(),
  val contacts: Map<String, Rule> = emptyMap(),
  val sending: Map<String, SendChoice> = emptyMap(),
) {
  /**
   * What to do with text in [lang] from [contact]: nothing if it's already the target; else the contact's rule, then
   * the language's rule, then ask (if [offer]). [lang] null = the language is unknown: only a
   * contact rule can decide, and there is nothing to offer.
   */
  fun decide(lang: String?, contact: String?): Decision {
    if (lang == target) return Decision.Hidden
    when (contact?.let { contacts[it] }) {
      Rule.Always -> return Decision.Auto
      Rule.Never -> return Decision.Hidden
      null -> {}
    }
    return when (languages[lang]) {
      Rule.Always -> Decision.Auto
      Rule.Never -> Decision.Hidden
      null -> if (offer && lang != null) Decision.Offer else Decision.Hidden
    }
  }

  /**
   * Whether knowing the language of a text from [contact] could make a difference, so that it is worth asking the
   * server for: no rule for the contact decides already, and there is a bar to ask in ([bar]) or a language that is always translated.
   */
  fun languageMatters(contact: String?, bar: Boolean): Boolean =
    contact?.let { contacts[it] } == null && ((bar && offer) || Rule.Always in languages.values)

  /** Whether text is translated without asking, where there is no bar to ask in (notifications, Peek). */
  fun autoTranslates(lang: String?, contact: String?): Boolean = decide(lang, contact) == Decision.Auto
}

/** The settings, kept in the app's [KeyValueStore] and observable by the screens. */
class TranslationPrefs(private val kv: KeyValueStore, defaultTarget: String = Languages.device()) {
  private val _settings = MutableStateFlow(load(defaultTarget))
  val settings: StateFlow<TranslationSettings> = _settings.asStateFlow()

  fun setOffer(offer: Boolean) = change { it.copy(offer = offer) }

  fun setTarget(target: String) = change { it.copy(target = target) }

  /** [rule] null removes the rule (back to asking). */
  fun setLanguage(lang: String, rule: Rule?) = change { it.copy(languages = it.languages.with(lang, rule)) }

  fun setContact(key: String, rule: Rule?) = change { it.copy(contacts = it.contacts.with(key, rule)) }

  /** [choice] null forgets it (back to asking). */
  fun setSending(key: String, choice: SendChoice?) = change { it.copy(sending = it.sending.with(key, choice)) }

  private fun change(transform: (TranslationSettings) -> TranslationSettings) {
    _settings.update(transform)
    kv.putString(KEY, CocoJson.encodeToString(_settings.value))
  }

  private fun load(defaultTarget: String): TranslationSettings =
    kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<TranslationSettings>(it) }.getOrNull() }
      ?: TranslationSettings(target = defaultTarget)

  private fun <T : Any> Map<String, T>.with(key: String, value: T?) = if (value == null) this - key else this + (key to value)

  private companion object {
    const val KEY = "translation"
  }
}

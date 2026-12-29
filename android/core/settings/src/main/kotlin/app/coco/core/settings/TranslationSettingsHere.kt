package app.coco.core.settings

import app.coco.core.ai.Languages
import app.coco.core.ai.Rule
import app.coco.core.ai.SendChoice
import app.coco.core.ai.TranslationPrefs

/** How translation behaves (core:ai), as `translation/…`. */
class TranslationSettingsHere(private val translation: TranslationPrefs) : SettingsHere {
  override fun read(): Map<String, String> = buildMap {
    val t = translation.settings.value
    if (!t.offer) put("translation/offer", "false")
    if (t.target != Languages.device()) put("translation/target", t.target)
    t.languages.forEach { (lang, rule) -> put("translation/language/$lang", rule.name) }
    t.contacts.forEach { (key, rule) -> put("translation/contact/$key", rule.name) }
    t.sending.forEach { (key, choice) -> put("translation/sending/$key", choice.into.orEmpty()) }
  }

  override fun write(name: String, value: String?) {
    val key = name.removePrefix("translation/").substringAfter('/', "")
    when (name.removeSuffix(key)) {
      "translation/offer" -> translation.setOffer(value?.toBooleanStrictOrNull() != false)
      "translation/target" -> translation.setTarget(value ?: Languages.device())
      "translation/language/" -> translation.setLanguage(key, value?.let { rule(it) ?: return })
      "translation/contact/" -> translation.setContact(key, value?.let { rule(it) ?: return })
      "translation/sending/" -> translation.setSending(key, value?.let { SendChoice(it.ifEmpty { null }) })
    }
  }

  private fun rule(name: String) = Rule.entries.firstOrNull { it.name == name }
}

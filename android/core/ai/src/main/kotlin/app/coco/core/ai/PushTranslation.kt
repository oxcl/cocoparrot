package app.coco.core.ai

import app.coco.core.common.OneTimeCode
import app.coco.core.items.CocoItem
import app.coco.core.items.dataString
import app.coco.core.items.text
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Translation of a notification: wherever an "Always translate" rule matches (the contact's, or the language's), the
 * notification text is translated like the screens are. Never asks (a notification has no bar) and never holds back
 * the original: the app posts that at once and replaces it with this when it comes back.
 *
 * The app runs [translate] as a follow-up of the notification (core:push `PushFollowUp`): the next message is not held
 * up, and the process stays alive until the translation is there.
 */
object PushTranslation {
  /** A notification translated later than this is one the person has read by then. */
  const val TIMEOUT_MS = 8_000L

  /**
   * [item] with its text translated, or null if no rule asks for it, the text is already in the target language, or
   * translating fails or takes too long. [contact] is the same key the screens use. [title] says whether the item's
   * title is text too (a mail subject; a messenger title is a name).
   *
   * What the item says in its own language stays with it ([original]): a one-time code found in it is found in the
   * translation too, so the notification keeps its Copy button.
   */
  suspend fun translate(item: CocoItem, client: TranslateClient, prefs: TranslationPrefs, contact: String?, title: Boolean): CocoItem? {
    val texts = listOfNotNull(item.title.takeIf { title && it.isNotBlank() }, item.snippet.takeIf { it.isNotBlank() })
    if (texts.isEmpty()) return null
    val settings = prefs.settings.value
    val language = LanguageDetector.dominant(texts)
    // A language the phone can't tell comes with the translation; then it shows whether a rule wanted it.
    val unknown = language == null && texts.any(LanguageDetector::undecided) && settings.languageMatters(contact, bar = false)
    if (!unknown && !settings.autoTranslates(language, contact)) return null
    val out = withTimeoutOrNull(TIMEOUT_MS) { orNull { client.translate(texts, settings.target) } } ?: return null
    if (unknown && !settings.autoTranslates(TranslateClient.mostly(texts, out), contact)) return null
    val byText = texts.zip(out.map { it.text }).toMap()
    val changed = item.copy(
      title = if (title) byText[item.title] ?: item.title else item.title,
      snippet = byText[item.snippet] ?: item.snippet,
    )
    if (changed == item) return null
    return keepCode(item, changed)?.let { it.copy(data = JsonObject(item.data + mapOf(TITLE to JsonPrimitive(item.title), SNIPPET to JsonPrimitive(item.snippet)))) }
  }

  /** The item as it arrived, for everything but showing it (what is stored, opened, answered). */
  fun original(item: CocoItem): CocoItem {
    if (!isTranslated(item)) return item
    return item.copy(
      title = item.dataString(TITLE).orEmpty(),
      snippet = item.dataString(SNIPPET).orEmpty(),
      data = JsonObject(item.data - TITLE - SNIPPET),
    )
  }

  fun isTranslated(item: CocoItem): Boolean = SNIPPET in item.data

  /**
   * [translated] with the one-time code of [original] still recognisable, or null (keep the original) when the
   * translation shows another code than was sent.
   */
  private fun keepCode(original: CocoItem, translated: CocoItem): CocoItem? {
    val sent = OneTimeCode.find(original.text)
    val shown = OneTimeCode.find(translated.text)
    return when {
      shown == sent -> translated
      // "code" is a word of the original language: say it again in the one the phone knows.
      sent != null && shown == null -> translated.copy(snippet = "${translated.snippet}\nCode: $sent".trim())
      // The translation made a code recognisable; it must be in the original, digit for digit.
      sent == null && shown != null && shown in digits(original.text) -> translated
      else -> null
    }
  }

  /** Every digit of [text] in order, ۱۲۳ and ١٢٣ as 123. */
  private fun digits(text: String) = text.mapNotNull { Character.digit(it, 10).takeIf { d -> d >= 0 } }.joinToString("")

  private const val TITLE = "originalTitle"
  private const val SNIPPET = "originalSnippet"
}

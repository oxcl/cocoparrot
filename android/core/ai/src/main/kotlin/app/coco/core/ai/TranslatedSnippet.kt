package app.coco.core.ai

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/**
 * The preview of a message in a list, translated where its conversation is (an "always" rule for [contact] or the
 * language matches, which the server is asked when the phone can't tell; pressing Translate in a chat sets one). Until the translation is there, and if it doesn't come, the
 * original. Call it in the row, so that only rows on the screen are translated.
 */
@Composable
fun translatedSnippet(text: String, contact: String, memory: TranslationMemory, prefs: TranslationPrefs, client: () -> TranslateClient): String {
  val settings by prefs.settings.collectAsStateWithLifecycle()
  val language = remember(text) { LanguageDetector.dominant(listOf(text)) }
  if (text.isBlank()) return text
  val known = memory.known(text, settings.target)
  val unknown = language == null && known == null && remember(text) { LanguageDetector.undecided(text) } && settings.languageMatters(contact, bar = false)
  if (!unknown && !settings.autoTranslates(language ?: known?.from, contact)) return text
  if (known == null) LaunchedEffect(text, settings.target) {
    delay(ROW_RESTS_MS)
    orNull { client().translate(listOf(text), settings.target) }
  }
  return known?.text ?: text
}

/** A row that scrolls past sooner isn't translated. */
private const val ROW_RESTS_MS = 200L

package app.coco.core.ai

import java.util.Locale

/** Language codes are lowercase primary subtags ("en", "hy", "fa"): what the server's translate API speaks too. */
object Languages {
  /** "Armenian" for "hy": the English name, or the code itself when Android doesn't know it. */
  fun name(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }

  /** The language of this phone's interface: where translations go unless settings say otherwise. */
  fun device(): String = Locale.getDefault().language.ifBlank { "en" }

  /** The ones the target picker offers first (the device language is always added). */
  val common = listOf("en", "hy", "fa", "ru", "ar", "de", "fr", "es", "it", "pt", "tr", "uk", "pl", "nl", "he", "el", "ka", "hi", "zh", "ja", "ko")
}

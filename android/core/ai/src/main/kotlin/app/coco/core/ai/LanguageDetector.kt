package app.coco.core.ai

/**
 * A small on-device language guess, so that most texts need no server call (which costs money) to be offered for
 * translating. Scripts decide most languages; Latin text is told apart by common words and is left undecided
 * ([detect] → null) when they don't clearly point to one language (names, codes, Armenian in Latin letters). What is
 * [undecided] here the server can tell: [TranslateClient.language].
 */
object LanguageDetector {
  /** The language the letters of [text] are mostly in, or null if unsure. */
  fun detect(text: String): String? = scored(text)?.first

  /** Whether [text] says something in a language this can't tell. */
  fun undecided(text: String): Boolean = scored(text)?.let { it.first == null } == true

  /**
   * The language most of the [texts] are in, weighted by their letters, or null when no language holds a clear
   * majority. A conversation is one language to the bar even if a message or two aren't. Texts that are [undecided]
   * count too: as [others], the language the server saw in them, or against every language while that is null.
   */
  fun dominant(texts: List<String>, others: String? = null): String? {
    val weights = HashMap<String, Int>()
    var total = 0
    for (t in texts) {
      val (lang, letters) = scored(t) ?: continue
      (lang ?: others)?.let { weights.merge(it, letters, Int::plus) }
      total += letters
    }
    val best = weights.maxByOrNull { it.value } ?: return null
    return best.key.takeIf { best.value * 2 > total }
  }

  /** (language or null if undecided, letters counted), or null when there are too few letters to be a language. */
  private fun scored(text: String): Pair<String?, Int>? {
    val clean = URL.replace(text, " ")
    val letters = IntArray(Script.entries.size)
    var count = 0
    var persian = false
    var ukrainian = false
    for (ch in clean) {
      if (!ch.isLetter()) continue
      count++
      letters[scriptOf(ch).ordinal]++
      if (ch in "پچژگکی") persian = true
      if (ch in "іїєґІЇЄҐ") ukrainian = true
    }
    if (count < MIN_LETTERS) return null
    val top = Script.entries.maxBy { letters[it.ordinal] }
    if (letters[top.ordinal] * 10 < count * 6) return null to count
    val n = letters[top.ordinal]
    val lang = when (top) {
      Script.Armenian -> "hy"
      Script.Georgian -> "ka"
      Script.Hebrew -> "he"
      Script.Arabic -> if (persian) "fa" else "ar"
      Script.Cyrillic -> if (ukrainian) "uk" else "ru"
      Script.Greek -> "el"
      Script.Devanagari -> "hi"
      Script.Thai -> "th"
      Script.Hangul -> "ko"
      Script.Kana -> "ja"
      Script.Han -> if (letters[Script.Kana.ordinal] > 0) "ja" else "zh"
      Script.Latin -> latin(clean)
      Script.Other -> null
    }
    return lang to n
  }

  private fun latin(text: String): String? {
    val words = WORD.findAll(text.lowercase()).map { it.value }.toList()
    if (words.size < 3) return null
    val scores = STOPWORDS.mapValues { (_, set) -> words.count { it in set } }
    val ranked = scores.entries.sortedByDescending { it.value }
    val best = ranked[0]
    val second = ranked.getOrNull(1)?.value ?: 0
    // Two clear hits, and a lead over the runner-up (es/pt/it share words).
    return best.key.takeIf { best.value >= 2 && best.value > second }
  }

  private enum class Script { Latin, Armenian, Georgian, Hebrew, Arabic, Cyrillic, Greek, Devanagari, Thai, Hangul, Kana, Han, Other }

  private fun scriptOf(ch: Char): Script = when (ch.code) {
    in 0x0041..0x024F -> Script.Latin
    in 0x0370..0x03FF -> Script.Greek
    in 0x0400..0x052F -> Script.Cyrillic
    in 0x0530..0x058F -> Script.Armenian
    in 0x0590..0x05FF -> Script.Hebrew
    in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> Script.Arabic
    in 0x0900..0x097F -> Script.Devanagari
    in 0x0E00..0x0E7F -> Script.Thai
    in 0x10A0..0x10FF -> Script.Georgian
    in 0x3040..0x30FF -> Script.Kana
    in 0x4E00..0x9FFF -> Script.Han
    in 0xAC00..0xD7AF, in 0x1100..0x11FF -> Script.Hangul
    else -> Script.Other
  }

  private const val MIN_LETTERS = 4
  private val URL = Regex("""https?://\S+|www\.\S+""")
  private val WORD = Regex("""\p{L}+""")

  private val STOPWORDS: Map<String, Set<String>> = mapOf(
    "en" to setOf("the", "and", "you", "that", "this", "with", "for", "are", "have", "not", "your", "will", "from", "what", "hello", "thanks", "please", "is", "it", "to", "of", "in"),
    "es" to setOf("el", "la", "los", "las", "que", "de", "y", "en", "un", "una", "por", "con", "para", "es", "no", "hola", "gracias", "pero", "como", "mañana"),
    "fr" to setOf("le", "la", "les", "des", "et", "est", "un", "une", "que", "pour", "pas", "vous", "nous", "dans", "bonjour", "merci", "avec", "je", "demain"),
    "de" to setOf("der", "die", "das", "und", "ist", "nicht", "ich", "du", "sie", "mit", "für", "ein", "eine", "auf", "hallo", "danke", "morgen", "wir"),
    "it" to setOf("il", "lo", "gli", "che", "di", "e", "un", "una", "per", "non", "con", "sono", "ciao", "grazie", "domani", "ma", "come", "del"),
    "pt" to setOf("o", "os", "as", "que", "de", "e", "um", "uma", "para", "não", "com", "você", "olá", "obrigado", "amanhã", "mas", "como", "do", "da"),
    "tr" to setOf("ve", "bir", "bu", "için", "ne", "ben", "sen", "merhaba", "teşekkürler", "yarın", "ama", "çok", "değil", "ile"),
    "pl" to setOf("i", "w", "nie", "na", "to", "jest", "się", "że", "z", "cześć", "dziękuję", "jutro", "ale", "jak", "do"),
    "nl" to setOf("de", "het", "een", "en", "van", "ik", "je", "niet", "dat", "is", "met", "hallo", "dank", "morgen", "maar", "voor"),
  )
}

package app.coco.dialer.data

/** Digits with what is written between them, and the pauses and codes that can be dialled (`*100#`, `123,,4#`). */
private val NUMBER = Regex("""[+*#(]*\d(?:[\d*#]|[\s().\-/\u2010-\u2015]|[,;](?=[\d,;*#]))*""")

/** The phone number in [text] that somebody copied, ready to dial: the longest one, without spaces and words. Null when there is none. */
fun numberIn(text: String): String? {
  // Digits of every script as the keypad has them and plain spaces, without the invisible marks that come along from web pages and contacts.
  val plain = buildString {
    text.take(2_000).forEach { c ->
      when {
        c.isDigit() -> append(c.digitToInt())
        c.category == CharCategory.SPACE_SEPARATOR -> append(' ')
        c.category != CharCategory.FORMAT -> append(c)
      }
    }
  }
  return plain.lines().flatMap { NUMBER.findAll(it) }
    .map { found -> found.value.filterIndexed { i, c -> c.isDigit() || c in "*#,;" || (c == '+' && found.value.take(i).none(Char::isDigit)) } }
    .maxByOrNull { it.count(Char::isDigit) }?.take(100)
}

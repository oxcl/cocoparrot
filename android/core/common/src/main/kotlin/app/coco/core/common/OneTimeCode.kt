package app.coco.core.common

/** One-time codes and text cleanup shared by notifications, Peek and lists (mail bodies, SMS). */
object OneTimeCode {
  private val keywordThenCode =
    Regex("(?i)(?:code|otp|passcode|\bpin|verification|verify|token|password)\\D{0,40}?\\b(\\d{3}[ -]\\d{3}|\\d{4,8})\\b")
  private val codeThenKeyword = Regex("(?i)\\b(\\d{3}[ -]\\d{3}|\\d{4,8})\\b[^\\n.]{0,30}?\\b(?:is|as)\\s+(?:your|the)\\b")

  /** One-time code found in a message ("Your code is 123456"), or null. Digits only, separators removed. */
  fun find(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val t = text.take(3000)
    val m = keywordThenCode.find(t) ?: codeThenKeyword.find(t) ?: return null
    return m.groupValues[1].replace(" ", "").replace("-", "")
  }
}

object TextCleanup {
  /**
   * Rough plain text from html for snippets, code and language detection: no tags, comments, scripts or styles.
   * Without [quotes] what stands in a blockquote is left out. One pass, whatever the html: it comes from strangers.
   * It stops after [max] characters of text.
   */
  fun htmlToText(h: String, quotes: Boolean = true, max: Int = Int.MAX_VALUE): String {
    val out = StringBuilder()
    var quoted = 0
    var i = 0
    while (i < h.length && out.length < max) {
      val tag = h.indexOf('<', i).let { if (it < 0) h.length else it }
      val isTag = tag + 1 < h.length && (h[tag + 1].isLetter() || h[tag + 1] in "/!?")
      if (quotes || quoted == 0) out.append(h, i, if (isTag) tag else minOf(tag + 1, h.length))
      if (!isTag) {
        i = tag + 1
        continue
      }
      out.append(' ')
      if (h.startsWith("<!--", tag)) {
        i = after(h, "-->", tag + 4)
        continue
      }
      val closing = h[tag + 1] == '/'
      val start = if (closing) tag + 2 else tag + 1
      var end = start
      while (end < h.length && h[end].isLetterOrDigit()) end++
      i = after(h, ">", end)
      when (h.substring(start, minOf(end, start + 12)).lowercase()) {
        "script", "style" -> if (!closing) i = after(h, ">", after(h, "</" + h.substring(start, end), i))
        "blockquote" -> quoted = if (closing) maxOf(0, quoted - 1) else quoted + 1
      }
    }
    return decodeEntities(out.toString()).replace(Regex("\\s+"), " ").trim()
  }

  /** Where [h] goes on after the next [mark], or its end when there is none. */
  private fun after(h: String, mark: String, from: Int): Int =
    h.indexOf(mark, from, ignoreCase = true).let { if (it < 0) h.length else it + mark.length }

  /** Decodes the common HTML entities that leak into snippets ("couldn&#39;t"). */
  fun decodeEntities(t: String): String {
    if ('&' !in t) return t
    return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);").replace(t) { m ->
      val e = m.groupValues[1]
      when {
        e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let(::character) ?: m.value
        e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::character) ?: m.value
        else -> when (e) {
          "amp" -> "&"
          "lt" -> "<"
          "gt" -> ">"
          "quot" -> "\""
          "apos" -> "'"
          else -> " "
        }
      }
    }
  }

  private fun character(code: Int): String? = if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else null

  /** Whitespace collapsed to single spaces, trimmed and cut to [max] characters: a notification/peek snippet. */
  fun snippet(text: String, max: Int = 600): String = text.replace(Regex("\\s+"), " ").trim().take(max)
}

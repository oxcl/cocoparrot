package app.coco.core.items

import java.text.Normalizer

/**
 * Text folding shared by every Coco search, on the phone and on the servers (`@coco/items`): compatibility forms
 * folded, accents and harakat dropped, Persian/Arabic letter variants unified, Persian/Arabic digits made ASCII,
 * zero-width characters dropped, lowercase. The vectors in packages/items/fixtures/normalize.json are the contract.
 */
object TextFold {
  fun normalize(s: String): String {
    if (s.all { it.code < 0x80 }) return s.lowercase() // most text: plain ASCII
    return StringBuilder(s.length).also { appendNormalized(it, s, null) }.toString()
  }

  /** Where [terms] (already folded) occur in [text], as merged, sorted ranges of the original text: for highlighting. */
  fun highlights(text: String, terms: List<String>): List<IntRange> {
    if (terms.isEmpty() || text.isEmpty()) return emptyList()
    val map = ArrayList<Int>(text.length)
    val norm = StringBuilder(text.length).also { appendNormalized(it, text, map) }.toString()
    val ranges = mutableListOf<IntRange>()
    for (t in terms) {
      if (t.isEmpty()) continue
      var from = 0
      while (true) {
        val at = norm.indexOf(t, from)
        if (at < 0) break
        val start = map[at]
        val endIdx = map[at + t.length - 1]
        ranges += start..(endIdx + Character.charCount(text.codePointAt(endIdx)) - 1)
        from = at + t.length
      }
    }
    ranges.sortBy { it.first }
    val merged = mutableListOf<IntRange>()
    for (r in ranges) {
      val last = merged.lastOrNull()
      if (last != null && r.first <= last.last + 1) merged[merged.size - 1] = last.first..maxOf(last.last, r.last) else merged += r
    }
    return merged
  }

  /** True when every term occurs in [haystack] (folded text). */
  fun matches(terms: List<String>, haystack: String) = terms.isNotEmpty() && terms.all { haystack.contains(it) }

  /** Folds [s] into [out]; with [map], records for each output char the index in [s] it came from. */
  private fun appendNormalized(out: StringBuilder, s: String, map: MutableList<Int>?) {
    var i = 0
    while (i < s.length) {
      val cp = s.codePointAt(i)
      val n = Character.charCount(cp)
      if (cp < 0x80) {
        out.append(cp.toChar().lowercaseChar())
        map?.add(i)
        i++
        continue
      }
      val decomposed = Normalizer.normalize(s.substring(i, i + n), Normalizer.Form.NFKD)
      var j = 0
      while (j < decomposed.length) {
        val c = decomposed.codePointAt(j)
        j += Character.charCount(c)
        val lower = (fold(c) ?: continue).lowercase().replace('ς', 'σ')
        out.append(lower)
        if (map != null) repeat(lower.length) { map.add(i) }
      }
      i += n
    }
  }

  private fun fold(c: Int): String? {
    if (Character.getType(c) == Character.NON_SPACING_MARK.toInt()) return null
    if (c in 0x06F0..0x06F9) return ('0' + (c - 0x06F0)).toString()
    if (c in 0x0660..0x0669) return ('0' + (c - 0x0660)).toString()
    return when (c) {
      0x064A, 0x0649 -> "\u06CC"
      0x0643 -> "\u06A9"
      0x0629 -> "\u0647"
      0x0623, 0x0625, 0x0622, 0x0671 -> "\u0627"
      0x0624 -> "\u0648"
      0x0640, 0x200C, 0x200D, 0x200B, 0xFEFF -> null
      else -> String(Character.toChars(c))
    }
  }
}

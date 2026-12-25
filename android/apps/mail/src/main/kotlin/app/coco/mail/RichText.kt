package app.coco.mail

import kotlinx.serialization.Serializable

/** What stands for an image in the text: one character, with the [Mark] that says which. */
const val IMAGE = '\uFFFC'

/**
 * How a part of a draft's text looks (docs/mail/API.md §5): "bold", "italic", "underline", "strike" or "large"; a "link" to
 * [href]; an "image", which is the draft's [file] and [width] pixels wide.
 */
@Serializable
data class Mark(val type: String, val start: Int, val end: Int, val href: String? = null, val file: String? = null, val width: Int? = null)

val STYLES = listOf("bold", "italic", "underline", "strike", "large")

/** The text of a mail and its formatting. Lists are plain text: lines that begin with "• " or "1. ". */
data class Rich(val text: String, val marks: List<Mark> = emptyList()) {
  /** Whether all of it from [start] to [end] is [type]. */
  fun has(type: String, start: Int, end: Int): Boolean {
    var at = start
    marks.filter { it.type == type }.sortedBy { it.start }.forEach { if (it.start <= at && it.end > at) at = it.end }
    return at >= end
  }

  /** The styles of the letter at [at]. */
  fun stylesAt(at: Int): Set<String> = if (at < 0) emptySet() else marks.filter { it.type in STYLES && it.start <= at && it.end > at }.mapTo(HashSet()) { it.type }

  fun styled(type: String, start: Int, end: Int, on: Boolean): Rich {
    if (end <= start) return this
    val (same, others) = marks.partition { it.type == type }
    if (!on) return copy(marks = tidy(others + same.flatMap { it.without(start, end) }))
    val touching = same.filter { it.start <= end && it.end >= start }
    return copy(marks = tidy(others + (same - touching.toSet()) + Mark(type, minOf(start, touching.minOfOrNull { it.start } ?: start), maxOf(end, touching.maxOfOrNull { it.end } ?: end))))
  }

  /** The link the cursor is in, or the selection touches. */
  fun linkAt(start: Int, end: Int): Mark? = marks.firstOrNull { it.type == "link" && it.start <= start && it.end >= end }

  /** [words] with a link to [href] in place of what is from [start] to [end]; without an [href] what is there stays, but no link. */
  fun linked(start: Int, end: Int, words: String, href: String?): Rich {
    val same = words == text.substring(start, end)
    val next = if (same) this else replaced(start, end - start, words, stylesAt(if (end > start) start else start - 1))
    val to = start + words.length
    val others = next.marks.flatMap { if (it.type == "link") it.without(start, to) else listOf(it) }
    return next.copy(marks = tidy(others + listOfNotNull(href?.let { Mark("link", start, to, href = it) })))
  }

  /** With [put] in place of the [cut] characters at [at], in the given [styles]. A link grows only from within. */
  fun replaced(at: Int, cut: Int, put: String, styles: Set<String>): Rich {
    val n = put.length
    val moved = marks.mapNotNull { m ->
      val start = if (m.start >= at + cut) m.start - cut + n else if (m.start >= at) at + n else m.start
      val end = if (m.end >= at + cut && m.end > at) m.end - cut + n else minOf(m.end, at)
      m.copy(start = start, end = end).takeIf { it.end > it.start }
    }
    val next = Rich(text.replaceRange(at, at + cut, put), tidy(moved))
    return if (n == 0) next else STYLES.fold(next) { r, s -> r.styled(s, at, at + n, s in styles) }
  }

  fun withImage(at: Int, cut: Int, file: String, width: Int): Rich =
    replaced(at, cut, IMAGE.toString(), emptySet()).let { it.copy(marks = tidy(it.marks + Mark("image", at, at + 1, file = file, width = width))) }

  /** The lines from [from] to [to] as list items, or plain lines again when all of them are; and where [to] is then. */
  fun listed(from: Int, to: Int, numbered: Boolean): Pair<Rich, Int> {
    val first = text.lastIndexOf('\n', from - 1).takeIf { from > 0 }?.plus(1) ?: 0
    val last = text.indexOf('\n', to).let { if (it < 0) text.length else it }
    val lines = text.substring(first, last).split('\n')
    val off = lines.all { (if (numbered) NUMBER else BULLET).containsMatchIn(it) }
    var next = this
    var at = first
    var end = to
    lines.forEachIndexed { i, line ->
      val old = ITEM.find(line)?.value.orEmpty()
      val new = if (off) "" else if (numbered) "${i + 1}. " else "• "
      next = next.replaced(at, old.length, new, emptySet())
      if (end >= at) end = maxOf(at + new.length, end + new.length - old.length)
      at += line.length - old.length + new.length + 1
    }
    return next to end
  }

  /** What a line break just typed before [at] brings with it: the next item of the list, or its end after an empty one. And where the cursor goes. */
  fun continued(at: Int): Pair<Rich, Int>? {
    val start = text.lastIndexOf('\n', at - 2).takeIf { at > 1 }?.plus(1) ?: 0
    val line = text.substring(start, at - 1)
    val item = ITEM.find(line)?.value ?: return null
    if (line == item && (at == text.length || text[at] == '\n')) return replaced(start, at - start, "", emptySet()) to start
    val next = item.dropLast(2).toIntOrNull()?.let { "${it + 1}. " } ?: "• "
    return replaced(at, 0, next, emptySet()) to at + next.length
  }

  private companion object {
    val BULLET = Regex("^• ")
    val NUMBER = Regex("^\\d{1,3}\\. ")
    val ITEM = Regex("^(• |\\d{1,3}\\. )")
  }
}

private fun Mark.without(from: Int, to: Int) = if (end <= from || start >= to) listOf(this) else listOf(copy(end = from), copy(start = to)).filter { it.end > it.start }
private fun tidy(marks: List<Mark>) = marks.sortedWith(compareBy({ it.start }, { -it.end }, { it.type }))

/** What a person typed as a link: an address of the web, of mail, or null for nothing usable. */
fun linkOf(typed: String): String? {
  val s = typed.trim()
  return when {
    s.isEmpty() || s.any { it.isWhitespace() } -> null
    Regex("^(https?://|mailto:|tel:).", RegexOption.IGNORE_CASE).containsMatchIn(s) -> s
    Regex("^[^@/:]+@[^@/:]+\\.[^@/:]+$").matches(s) -> "mailto:$s"
    Regex("^[^/:]+\\.[^/:.]+(:\\d+)?([/?#].*)?$").matches(s) -> "https://$s"
    else -> null
  }
}

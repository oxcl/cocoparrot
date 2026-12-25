package app.coco.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * [text] with [ranges] (search matches) in bold [color] on [background]. Out-of-range ranges are ignored; one that ends
 * inside an emoji (a surrogate pair) takes the whole of it, as half of one can't be drawn.
 */
fun highlighted(text: String, ranges: List<IntRange>, color: Color, background: Color): AnnotatedString =
  buildAnnotatedString {
    append(text)
    for (r in ranges) {
      if (r.first < 0 || r.last >= text.length) continue
      val start = text.wholeCharacterStart(r.first)
      val end = text.wholeCharacterStart(r.last + 1).let { if (it <= r.last) it + 2 else it }
      addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = color, background = background), start, end)
    }
  }

/** Starts a long text shortly before the first match, so the match shows within a few lines. Ranges are shifted. */
fun snippetAround(body: String, ranges: List<IntRange>): Pair<String, List<IntRange>> {
  val first = ranges.firstOrNull()?.first ?: return body to ranges
  if (first < 60) return body to ranges
  var start = first - 30
  val space = body.lastIndexOf(' ', start)
  if (space in (start - 15)..start) start = space + 1
  start = body.wholeCharacterStart(start)
  val prefix = "…"
  val shift = start - prefix.length
  return (prefix + body.substring(start)) to ranges.filter { it.first >= start }.map { (it.first - shift)..(it.last - shift) }
}

/** [at], or one before it when it falls between the two halves of a surrogate pair. */
private fun String.wholeCharacterStart(at: Int): Int =
  if (at in 1 until length && this[at].isLowSurrogate() && this[at - 1].isHighSurrogate()) at - 1 else at

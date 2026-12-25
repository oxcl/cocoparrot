package app.coco.assistant.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

/** A part of an answer that stands by itself. The texts still have their inline marks ([inline]). */
sealed interface Block {
  data class Paragraph(val text: String) : Block
  data class Heading(val text: String) : Block

  /** [marker]: "•" or a number; [depth]: how far inside other lists. */
  data class Item(val marker: String, val text: String, val depth: Int) : Block
  data class Quote(val text: String) : Block
  data class Code(val text: String) : Block
  data object Line : Block
}

private val FENCE = Regex("""^\s*(```+|~~~+).*$""")
private val HEADING = Regex("""^#{1,6}\s+(.+?)\s*#*$""")
private val ITEM = Regex("""^(\s*)([-*+]|\d{1,4}[.)])\s+(.*)$""")
private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
private val QUOTE = Regex("""^\s*>\s?(.*)$""")

/** The Markdown that Coco is told it may write. What is anything else, or isn't finished yet, stays as it is. */
fun blocks(markdown: String): List<Block> {
  val blocks = mutableListOf<Block>()
  val open = mutableListOf<String>()
  fun close() {
    if (open.isNotEmpty()) blocks += Block.Paragraph(open.joinToString("\n"))
    open.clear()
  }
  val lines = markdown.lines().iterator()
  while (lines.hasNext()) {
    val line = lines.next()
    val fence = FENCE.matchEntire(line)?.groupValues?.get(1)
    val item = ITEM.matchEntire(line)
    val quote = QUOTE.matchEntire(line)
    val last = blocks.lastOrNull()
    when {
      fence != null -> {
        close()
        val code = mutableListOf<String>()
        while (lines.hasNext()) {
          val next = lines.next()
          if (next.trim().startsWith(fence)) break
          code += next
        }
        blocks += Block.Code(code.joinToString("\n"))
      }
      line.isBlank() -> close()
      RULE.matches(line) -> { close(); blocks += Block.Line }
      HEADING.matches(line) -> { close(); blocks += Block.Heading(HEADING.matchEntire(line)!!.groupValues[1]) }
      item != null -> {
        close()
        val (space, marker, text) = item.destructured
        blocks += Block.Item(if (marker[0].isDigit()) marker else "•", text, (space.replace("\t", "    ").length + 1) / 3)
      }
      quote != null -> {
        close()
        if (last is Block.Quote) blocks[blocks.lastIndex] = Block.Quote(last.text + "\n" + quote.groupValues[1]) else blocks += Block.Quote(quote.groupValues[1])
      }
      // An indented line goes on with the item above it.
      open.isEmpty() && last is Block.Item && line.startsWith("  ") -> blocks[blocks.lastIndex] = last.copy(text = last.text + "\n" + line.trim())
      else -> open += line.trimEnd()
    }
  }
  close()
  return blocks
}

private val INLINE = Regex(
  listOf(
    """(`+)(?<code>.+?)\1""",
    """\*\*(?<bold>.+?)\*\*""",
    """(?<![*\w])\*(?![\s*])(?<star>[^*]+?)(?<!\s)\*(?!\*)""",
    """(?<!\w)_(?![\s_])(?<line>[^_]+?)(?<!\s)_(?!\w)""",
    """~~(?<gone>.+?)~~""",
    """\[(?<name>[^\]]+)]\((?<url>https?://[^\s)]+)\)""",
  ).joinToString("|"),
)

/** The text without its marks, looking the way they say. */
fun inline(text: String, link: Color, code: Color): AnnotatedString = buildAnnotatedString { styled(text, link, code) }

private fun AnnotatedString.Builder.styled(text: String, link: Color, code: Color) {
  var at = 0
  for (match in INLINE.findAll(text)) {
    append(text.substring(at, match.range.first))
    at = match.range.last + 1
    fun part(name: String) = match.groups[name]?.value
    part("code")?.let { withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = code)) { append(it.trim()) } }
    part("bold")?.let { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { styled(it, link, code) } }
    (part("star") ?: part("line"))?.let { withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { styled(it, link, code) } }
    part("gone")?.let { withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { styled(it, link, code) } }
    part("name")?.let { name ->
      withLink(LinkAnnotation.Url(part("url")!!, TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline)))) { styled(name, link, code) }
    }
  }
  append(text.substring(at))
}

/** Whether a text is written from right to left, by its first letter. */
fun rightToLeft(text: String): Boolean = when (text.firstOrNull { it.isLetter() }?.directionality) {
  CharDirectionality.RIGHT_TO_LEFT, CharDirectionality.RIGHT_TO_LEFT_ARABIC -> true
  else -> false
}

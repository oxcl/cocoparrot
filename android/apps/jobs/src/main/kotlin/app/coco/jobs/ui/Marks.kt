package app.coco.jobs.ui

// The owner's marks for the website: **words**{hl}, {ul}, {circle} or {b}; without one, highlighted (workers/jobs/src/emphasis.ts).

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.Tones
import app.coco.core.ui.colors

private val MARKS = Regex("""\*\*(.+?)\*\*(?:\{(hl|ul|circle|b)\})?""")
private const val HIGHLIGHT = "hl"
private const val CIRCLE = "circle"
private val PENS = listOf(HIGHLIGHT to "Highlight", "ul" to "Underline", CIRCLE to "Circle", "b" to "Bold")

/** Marked words, by where they stand in the text without the marks. */
data class Mark(val from: Int, val to: Int, val pen: String)

/** A text without the marks: as it stands on a CV. */
fun plainWords(text: String): String = text.replace(MARKS, "$1")

fun marksIn(text: String): List<Mark> {
  var gone = 0
  return MARKS.findAll(text).map { m ->
    val from = m.range.first - gone
    val words = m.groupValues[1].length
    gone += m.value.length - words
    Mark(from, from + words, m.groupValues[2].ifEmpty { HIGHLIGHT })
  }.toList()
}

/** Where a place in the written text is in the text without the marks. */
private fun plainPlace(text: String, at: Int): Int {
  var gone = 0
  for (m in MARKS.findAll(text)) {
    val words = m.groups[1]!!.range
    if (at <= m.range.first) break
    gone += minOf(at, words.first) - m.range.first
    if (at > words.last + 1) gone += minOf(at, m.range.last + 1) - (words.last + 1)
  }
  return at - gone
}

/**
 * The text with the selected words marked with [pen], or without a mark when it is null or they have that one already.
 * Marks don't lie in each other and end with their line. Null when no words are selected, or signs of a mark.
 */
fun marked(field: TextFieldValue, pen: String?): TextFieldValue? {
  val plain = plainWords(field.text)
  var from = plainPlace(field.text, field.selection.min)
  var to = plainPlace(field.text, field.selection.max)
  while (from < to && plain[from].isWhitespace()) from++
  plain.indexOf('\n', from).let { if (it in from until to) to = it }
  while (to > from && plain[to - 1].isWhitespace()) to--
  if (from == to || "**" in plain.substring(from, to)) return null
  val old = marksIn(field.text)
  val mine = pen?.let { Mark(from, to, it) }?.takeIf { it !in old }
  val marks = (old.filter { it.to <= from || it.from >= to } + listOfNotNull(mine)).sortedBy { it.from }
  var selection = TextRange.Zero
  var done = 0
  val text = buildString {
    fun plainUntil(end: Int) {
      if (mine == null && from in done..end && to <= end) selection = TextRange(length + from - done, length + to - done)
      append(plain, done, end)
      done = end
    }
    for (m in marks) {
      plainUntil(m.from)
      val start = length
      append("**").append(plain, m.from, m.to).append("**{").append(m.pen).append('}')
      done = m.to
      if (m === mine) selection = TextRange(start, length)
    }
    plainUntil(plain.length)
  }
  return TextFieldValue(text, selection)
}

@Composable
private fun penStyles(): (String) -> SpanStyle {
  val (yellow, onYellow) = Tones.Amber.colors()
  val accent = MaterialTheme.colorScheme.primary
  return { pen ->
    when (pen) {
      HIGHLIGHT -> SpanStyle(background = yellow, color = onYellow)
      "ul" -> SpanStyle(textDecoration = TextDecoration.Underline)
      CIRCLE -> SpanStyle(color = accent, fontWeight = FontWeight.Medium)
      else -> SpanStyle(fontWeight = FontWeight.Bold)
    }
  }
}

/** The text without the marks, its marked words in their look. [MarkedText] draws the circles too. */
@Composable
fun markedWords(text: String): AnnotatedString {
  val style = penStyles()
  return AnnotatedString(plainWords(text), marksIn(text).map { AnnotatedString.Range(style(it.pen), it.from, it.to) })
}

/** A text of the owner as the website is to show it. */
@Composable
fun MarkedText(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current) {
  val circles = remember(text) { marksIn(text).filter { it.pen == CIRCLE } }
  val line = MaterialTheme.colorScheme.primary
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    markedWords(text),
    modifier.drawBehind {
      val now = layout ?: return@drawBehind
      for (c in circles) if (c.to <= now.layoutInput.text.length) for (row in now.getLineForOffset(c.from)..now.getLineForOffset(c.to - 1)) {
        val first = now.getBoundingBox(maxOf(c.from, now.getLineStart(row)))
        val last = now.getBoundingBox(minOf(c.to, now.getLineEnd(row, visibleEnd = true)) - 1)
        val left = minOf(first.left, last.left) - 3.dp.toPx()
        val right = maxOf(first.right, last.right) + 3.dp.toPx()
        drawRoundRect(line, Offset(left, first.top), Size(right - left, first.height), CornerRadius(first.height / 2), Stroke(1.5.dp.toPx()))
      }
    },
    style = style,
    onTextLayout = { layout = it },
  )
}

/** A text of any length whose words can be marked: select them, then tap how. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarkedField(value: String, onChange: (String) -> Unit, label: String, hint: String? = null, minLines: Int = 6) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  var typed by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
  var asked by remember { mutableStateOf(false) }
  val field = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
  val style = penStyles()
  val faint = MaterialTheme.colorScheme.outline

  fun set(to: TextFieldValue) {
    typed = to
    asked = false
    if (to.text != value) onChange(to.text)
  }
  CocoTextField(
    field, ::set, Modifier.fillMaxWidth(),
    label = { Text(label) },
    supportingText = hint?.let { { Text(it) } },
    minLines = minLines,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    visualTransformation = { TransformedText(inItsLook(it.text, style, faint), OffsetMapping.Identity) },
  )
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    (PENS + (null to "No mark")).forEach { (pen, name) ->
      SecondaryButton(onClick = { marked(field, pen)?.let(::set) ?: run { asked = true } }) { Text(if (pen == null) AnnotatedString(name) else AnnotatedString(name, style(pen))) }
    }
  }
  Hint(if (asked) "Select the words in the text first." else "Select words to mark them on your website. A CV shows them plain.")
}

/** What is typed, with the marked words in their look and the signs around them faint. */
private fun inItsLook(text: String, style: (String) -> SpanStyle, faint: Color): AnnotatedString = buildAnnotatedString {
  append(text)
  for (m in MARKS.findAll(text)) {
    val words = m.groups[1]!!.range
    addStyle(SpanStyle(color = faint), m.range.first, words.first)
    addStyle(style(m.groupValues[2].ifEmpty { HIGHLIGHT }), words.first, words.last + 1)
    addStyle(SpanStyle(color = faint), words.last + 1, m.range.last + 1)
  }
}

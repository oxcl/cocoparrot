package app.coco.mail

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import app.coco.core.ui.CocoTheme
import kotlinx.coroutines.launch

/**
 * What is written, with its formatting, and what the bar under it does to it. [rich] is the truth; the text field shows it and
 * says what was typed. ([RichEditor])
 */
class RichState(start: Rich, private val onChange: (Rich) -> Unit) {
  var rich = start
    private set

  /** The styles at the cursor or of the whole selection: what is on in the bar. */
  var active by mutableStateOf(emptySet<String>())
    private set
  var canUndo by mutableStateOf(false)
    private set
  var canRedo by mutableStateOf(false)
    private set
  var focused by mutableStateOf(false)
    internal set

  internal var field: RichField? = null
  var selection = 0 to 0
    private set

  /** Chosen for what is typed next, where the cursor is; null: as the letter before it. */
  private var typing: Set<String>? = null
  private val undos = ArrayDeque<Pair<Rich, Int>>()
  private val redos = ArrayDeque<Pair<Rich, Int>>()
  private var lastTyped = 0L

  /** What is being said, from where to where it is in the text so far. */
  private var said: IntRange? = null

  /** Typing ends the listening. */
  internal var onTyped: () -> Unit = {}

  internal fun selected(start: Int, end: Int) {
    if (start to end == selection) return
    selection = start to end
    typing = null
    showActive()
  }

  private fun showActive() {
    val (start, end) = selection
    active = typing ?: if (end > start) STYLES.filterTo(HashSet()) { rich.has(it, start, minOf(end, rich.text.length)) } else rich.stylesAt(start - 1)
  }

  /** The styles for what is typed at [at], over [cut] characters. Asked before the change: the cursor moves with it. */
  internal fun stylesFor(at: Int, cut: Int): Set<String> = typing ?: rich.stylesAt(if (cut > 0) at else at - 1)

  /** Typed, pasted, corrected or deleted in the field. */
  internal fun typed(at: Int, cut: Int, put: String, styles: Set<String>, now: Long) {
    // The keyboard replaces whole words; what is the same in them wasn't changed.
    val old = rich.text.substring(at, at + cut)
    val same = old.commonPrefixWith(put).length
    val tail = old.drop(same).commonSuffixWith(put.drop(same)).length
    val from = at + same
    val words = put.substring(same, put.length - tail)
    if (cut - same - tail == 0 && words.isEmpty()) return
    said = null
    onTyped()
    remember(together = now - lastTyped < TOGETHER_MS && words != "\n")
    lastTyped = now
    rich = rich.replaced(from, cut - same - tail, words, styles)
    val list = if (words == "\n" && cut - same - tail == 0) rich.continued(from + 1) else null
    if (list != null) show(list.first, list.second) else changed()
  }

  /** One step for undoing; what is typed in one go is one step. */
  private fun remember(together: Boolean = false) {
    redos.clear()
    if (!together || undos.isEmpty()) undos.addLast(rich to selection.second)
    if (undos.size > MAX_STEPS) undos.removeFirst()
    if (!together) lastTyped = 0
  }

  private fun show(next: Rich, cursor: Int, until: Int = cursor) {
    rich = next
    selection = cursor to until
    typing = null
    field?.show(next, cursor, until)
    changed()
  }

  private fun changed() {
    canUndo = undos.isNotEmpty()
    canRedo = redos.isNotEmpty()
    showActive()
    field?.style(rich)
    onChange(rich)
  }

  fun undo() {
    val (before, cursor) = undos.removeLastOrNull() ?: return
    redos.addLast(rich to selection.second)
    lastTyped = 0
    show(before, minOf(cursor, before.text.length))
  }

  fun redo() {
    val (after, cursor) = redos.removeLastOrNull() ?: return
    undos.addLast(rich to selection.second)
    lastTyped = 0
    show(after, minOf(cursor, after.text.length))
  }

  /** [words] is all that was said until now: it goes to the cursor or over the selection, and then over what it was before. */
  fun say(words: String) {
    val (start, end) = said?.let { it.first to it.last + 1 } ?: selection
    remember(together = said != null)
    val put = if (said == null && start > 0 && !rich.text[start - 1].isWhitespace()) " $words" else words
    val from = if (put.length > words.length) start + 1 else start
    show(rich.replaced(start, end - start, put, rich.stylesAt(start - 1)), start + put.length)
    said = from until from + words.length
  }

  /** The next words are another speech. */
  fun saidAll() { said = null }

  fun toggle(type: String) {
    val (start, end) = selection
    val on = type !in active
    if (start == end) {
      typing = if (on) active + type else active - type
      return showActive()
    }
    remember()
    show(rich.styled(type, start, end, on), start, end)
  }

  fun list(numbered: Boolean) {
    remember()
    val (next, cursor) = rich.listed(selection.first, selection.second, numbered)
    show(next, cursor)
  }

  fun link(start: Int, end: Int, words: String, href: String?) {
    remember()
    show(rich.linked(start, end, words, href), start + words.length)
  }

  fun image(file: String, width: Int) {
    remember()
    val (start, end) = selection
    // On a line of its own, with room to write on under it.
    var next = rich
    var at = start
    var cut = end - start
    if (at > 0 && next.text[at - 1] != '\n') { next = next.replaced(at, cut, "\n", emptySet()); cut = 0; at++ }
    next = next.withImage(at, cut, file, width)
    if (next.text.getOrNull(at + 1) != '\n') next = next.replaced(at + 1, 0, "\n", emptySet())
    show(next, at + 2)
  }

  fun focus() { field?.write() }

  private companion object {
    const val TOGETHER_MS = 1_200L
    const val MAX_STEPS = 100
  }
}

/** The text field of a mail. The phone's own and not Compose's, which can't show an image in its text. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class RichField(context: Context, private val state: RichState, private val image: (String) -> Drawable, private val onCursor: (Rect) -> Unit) : EditText(context) {
  private val ready = true // false while the constructor of EditText already asks things
  private var own = false
  private var bold: Typeface? = null
  private var link = 0

  init {
    background = null
    isSaveEnabled = false // the draft is kept elsewhere
    gravity = Gravity.TOP or Gravity.START
    textDirection = TEXT_DIRECTION_FIRST_STRONG
    inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
    setText(state.rich.text)
    addTextChangedListener(object : TextWatcher {
      private var styles = emptySet<String>()
      private var change: Triple<Int, Int, String>? = null
      override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) { if (!own) styles = state.stylesFor(start, count) }
      override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) { if (!own) change = Triple(start, before, s.substring(start, start + count)) }
      override fun afterTextChanged(s: Editable) {
        val (at, cut, put) = change ?: return
        change = null
        state.typed(at, cut, put, styles, System.currentTimeMillis())
        follow()
      }
    })
  }

  fun look(typeface: Typeface, bold: Typeface, sizeSp: Float, lineSp: Float, text: Int, hint: Int, link: Int, selection: Int) {
    if (this.bold == null) {
      this.typeface = typeface
      setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
      // Added, not multiplied, which would leave a gap under an image. Inter's own lines are 1.21 high.
      setLineSpacing(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, lineSp - sizeSp * 1.21f, resources.displayMetrics), 1f)
    }
    this.bold = bold
    setTextColor(text)
    setHintTextColor(hint)
    highlightColor = selection
    if (this.link != link) {
      this.link = link
      if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = GradientDrawable().apply { setColor(link); setSize((2 * resources.displayMetrics.density).toInt(), 0) }
      editableText.getSpans(0, length(), Shown::class.java).forEach { editableText.removeSpan(it) }
      style(state.rich)
    }
  }

  /** Puts [next] into the field, touching only what is different, so that the keyboard keeps up. */
  fun show(next: Rich, cursor: Int, until: Int) {
    val now = text.toString()
    val head = now.commonPrefixWith(next.text).length
    val tail = now.drop(head).commonSuffixWith(next.text.drop(head)).length
    own = true
    if (now != next.text) editableText.replace(head, now.length - tail, next.text.substring(head, next.text.length - tail))
    style(next)
    setSelection(cursor.coerceAtMost(length()), until.coerceAtMost(length()))
    own = false
    follow()
  }

  /** The formatting of [rich] on the text, which it has already. */
  fun style(rich: Rich) {
    val spans = editableText
    if (spans.length != rich.text.length) return
    val wanted = rich.marks.toMutableSet()
    spans.getSpans(0, spans.length, Shown::class.java).forEach { s ->
      val there = s.mark.copy(start = spans.getSpanStart(s), end = spans.getSpanEnd(s))
      if (!wanted.remove(there)) spans.removeSpan(s)
    }
    wanted.forEach { m -> spans.setSpan(shown(m), m.start, m.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
  }

  private fun shown(m: Mark): Shown = when (m.type) {
    "bold" -> LetterSpan(m) { it.typeface = bold }
    "italic" -> LetterSpan(m) { it.textSkewX = -0.2f }
    "large" -> LetterSpan(m) { it.textSize *= 1.4f }
    "underline" -> Underlined(m)
    "strike" -> Struck(m)
    "image" -> ImageMark(m, image(m.file.orEmpty()), 12 * resources.displayMetrics.density) { width - paddingLeft - paddingRight }
    else -> LetterSpan(m) { it.color = link; it.isUnderlineText = true }
  }

  /** An image has come in: its line gets its height. */
  fun reload(file: String) {
    editableText.getSpans(0, length(), ImageMark::class.java).filter { it.mark.file == file }.forEach { editableText.removeSpan(it) }
    style(state.rich)
  }

  fun write() {
    requestFocus()
    ViewCompat.getWindowInsetsController(this)?.show(androidx.core.view.WindowInsetsCompat.Type.ime())
  }

  override fun onSelectionChanged(selStart: Int, selEnd: Int) {
    super.onSelectionChanged(selStart, selEnd)
    if (!ready || own || selStart < 0) return
    state.selected(minOf(selStart, selEnd), maxOf(selStart, selEnd))
    follow()
  }

  override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
    super.onFocusChanged(focused, direction, previouslyFocusedRect)
    if (!ready) return
    state.focused = focused
    follow()
  }

  /** What was written elsewhere comes in as words only, and undoing is ours: the field's own doesn't know the formatting. */
  override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
    android.R.id.paste -> super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
    android.R.id.undo -> { state.undo(); true }
    android.R.id.redo -> { state.redo(); true }
    else -> super.onTextContextMenuItem(id)
  }

  private fun follow() {
    if (!isFocused) return
    post {
      val lines = layout ?: return@post
      val line = lines.getLineForOffset(selectionEnd.coerceIn(0, length()))
      onCursor(Rect(0, lines.getLineTop(line) + totalPaddingTop, width, lines.getLineBottom(line) + totalPaddingTop))
    }
  }
}

/** A [Mark] as the field draws it. */
private interface Shown { val mark: Mark }

private class LetterSpan(override val mark: Mark, private val f: (TextPaint) -> Unit) : MetricAffectingSpan(), Shown {
  override fun updateDrawState(tp: TextPaint) = f(tp)
  override fun updateMeasureState(tp: TextPaint) = f(tp)
}
private class Underlined(override val mark: Mark) : UnderlineSpan(), Shown
private class Struck(override val mark: Mark) : StrikethroughSpan(), Shown

/** An image as wide as it is, but no wider than the page. */
private class ImageMark(override val mark: Mark, private val drawable: Drawable, private val corner: Float, private val room: () -> Int) : ReplacementSpan(), Shown {
  private fun fit(): Rect {
    val width = minOf(room().takeIf { it > 0 } ?: drawable.intrinsicWidth, drawable.intrinsicWidth).coerceAtLeast(1)
    return Rect(0, 0, width, (width.toLong() * drawable.intrinsicHeight / drawable.intrinsicWidth.coerceAtLeast(1)).toInt().coerceAtLeast(1))
  }

  override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
    val r = fit()
    fm?.apply { ascent = -r.height(); top = ascent; descent = 0; bottom = 0 }
    return r.width()
  }

  override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
    val r = fit()
    canvas.save()
    canvas.translate(x, (y - r.height()).toFloat())
    drawable.bounds = r
    canvas.clipPath(Path().apply { addRoundRect(RectF(r), corner, corner, Path.Direction.CW) })
    drawable.draw(canvas)
    canvas.restore()
  }
}

/** Where a mail is written. [load] gets an image of the draft; [onImages] takes what a keyboard or the clipboard brings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RichEditor(state: RichState, hint: String, load: suspend (file: String) -> android.graphics.Bitmap?, onImages: (List<Uri>) -> Unit, modifier: Modifier = Modifier) {
  val style = MaterialTheme.typography.bodyLarge
  val fonts = LocalFontFamilyResolver.current
  val regular by fonts.resolve(style.fontFamily, FontWeight.Normal)
  val bold by fonts.resolve(style.fontFamily, FontWeight.Bold)
  val scheme = MaterialTheme.colorScheme
  val waiting = CocoTheme.colors.quiet.toArgb()
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val view = remember { BringIntoViewRequester() }
  val images = remember { HashMap<String, Drawable>() }

  AndroidView(
    factory = { ctx ->
      // Until it is there, an image is a quiet box.
      fun drawable(file: String): Drawable = images.getOrPut(file) {
        scope.launch {
          val bitmap = load(file) ?: return@launch
          bitmap.density = 160 // a pixel of it is a dp, as in a browser
          images[file] = BitmapDrawable(ctx.resources, bitmap)
          state.field?.reload(file)
        }
        GradientDrawable().apply { setColor(waiting); with(density) { setSize(120.dp.roundToPx(), 80.dp.roundToPx()) } }
      }
      RichField(ctx, state, ::drawable) { r ->
        scope.launch { view.bringIntoView(with(density) { androidx.compose.ui.geometry.Rect(r.left.toFloat(), r.top - 8.dp.toPx(), r.right.toFloat(), r.bottom + 16.dp.toPx()) }) }
      }.also { f ->
        state.field = f
        f.setPadding(0, 0, 0, 0)
        if (Build.VERSION.SDK_INT >= 31) ViewCompat.setOnReceiveContentListener(f, arrayOf("image/*")) { _, payload ->
          val parts = payload.partition { it.uri != null }
          parts.first?.clip?.let { clip -> onImages((0 until clip.itemCount).map { clip.getItemAt(it).uri }) }
          parts.second
        }
      }
    },
    modifier = modifier.bringIntoViewRequester(view),
    onRelease = { if (state.field === it) state.field = null },
    update = {
      it.hint = hint
      it.look(regular as Typeface, bold as Typeface, style.fontSize.value, style.lineHeight.value, scheme.onSurface.toArgb(), scheme.onSurfaceVariant.toArgb(), scheme.primary.toArgb(), scheme.primary.copy(alpha = 0.3f).toArgb())
    },
  )
}

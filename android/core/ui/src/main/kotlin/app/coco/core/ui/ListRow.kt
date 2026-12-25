package app.coco.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** The lighter rounded panel something open lies on: a mail, a text to read. */
@Composable
fun ListSheet(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
  Surface(modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, bottom = 4.dp), shape = CocoTheme.cardShape, color = CocoTheme.colors.card, content = content)

/**
 * The row every Coco list is made of: [start] (an avatar, a [StarButton]), then [title] in bold with [time] at the end of its
 * line, an optional [subtitle] (mail's subject), the [snippet] and a quiet [footer], closed by a thin line. [unread] marks it
 * with a dot of the accent, or the number when it is more than one. [leading] adds small icons before the title
 * (pinned, starred), [labels] pills under the text. [onPress] fires the moment a finger touches the row (to prefetch).
 * [snippetMinLines] reserves room for that many snippet lines, so the rows of a list are all the same height.
 *
 * A long-press calls [onLongClick] (apps start their selection mode with it); while a list is in selection mode every
 * row gets [selected] (true/false: a [TickBox] before [start]), otherwise it stays null.
 * [wrap] is for text the app itself writes (a date, a name): it is shown whole on as many lines as it needs; without it
 * long text such as a message is a preview, cut with "…". In a [compact] row the labels stand at the end of the
 * second line, under the time, and the dot of an unread one before its title. [snippetIcon] marks a snippet that isn't the
 * item's own text (a preview an AI wrote). [end] stands after the title in place of the [time] (a status), and [below] under
 * everything (a button for this row).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CocoListRow(
  title: AnnotatedString,
  time: String,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
  unread: Int = 0,
  subtitle: AnnotatedString? = null,
  snippet: AnnotatedString? = null,
  snippetMaxLines: Int = 2,
  snippetMinLines: Int = 1,
  snippetColor: Color? = null,
  footer: String? = null,
  labels: List<String> = emptyList(),
  leading: (@Composable RowScope.() -> Unit)? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  onPress: (() -> Unit)? = null,
  wrap: Boolean = false,
  compact: Boolean = false,
  snippetIcon: ImageVector? = null,
  start: (@Composable () -> Unit)? = null,
  end: (@Composable () -> Unit)? = null,
  below: (@Composable () -> Unit)? = null,
) {
  val isUnread = unread > 0
  val paper = CocoTheme.colors.paper
  val lines = if (wrap) Int.MAX_VALUE else 1
  val type = MaterialTheme.typography
  val titleStyle = type.titleMedium.evenLines()
  val bodyStyle = type.bodyMedium.evenLines()
  val smallStyle = type.labelMedium.evenLines()
  val timeText = @Composable { modifier: Modifier ->
    Text(
      time,
      style = smallStyle,
      color = if (isUnread && !compact && !paper) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = modifier.padding(start = 12.dp),
    )
  }
  Surface(
    color = if (paper) Color.Transparent else CocoTheme.colors.card,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = modifier.fillMaxWidth()
      .then(if (paper) Modifier.clip(MaterialTheme.shapes.small) else Modifier)
      .then(
        if (onPress == null) Modifier
        // observes only; never consumes the gesture
        else Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false); onPress() } },
      )
      .then(if (onClick == null) Modifier else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)),
  ) {
    Column {
      Row(Modifier.padding(horizontal = 14.dp, vertical = if (paper) 14.dp else 12.dp)) {
        if (selected != null) TickBox(selected, Modifier.padding(end = 12.dp).align(Alignment.CenterVertically))
        if (start != null) {
          Box(Modifier.size(42.dp).align(if (compact) Alignment.CenterVertically else Alignment.Top), contentAlignment = Alignment.Center) { start() }
          Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
          // The time shares only this line (the first one of a wrapped title): everything below has the row's full width.
          Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).alignByBaseline(), verticalAlignment = Alignment.CenterVertically) {
              if (compact && isUnread) UnreadMark(1, Modifier.padding(end = 7.dp))
              leading?.invoke(this)
              Text(title, style = titleStyle, fontWeight = if (isUnread) (if (paper) FontWeight.SemiBold else FontWeight.Bold) else if (compact || paper) FontWeight.Medium else FontWeight.SemiBold, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.atMostLines(lines, titleStyle))
            }
            if (end != null) Box(Modifier.padding(start = 12.dp)) { end() }
            else if (time.isNotEmpty()) timeText(Modifier.alignByBaseline())
          }
          // Room for [snippetMinLines] and the labels, whatever is in them: rows of a list are equally tall.
          val room = with(LocalDensity.current) {
            if (snippet == null || snippetMinLines <= 1) 0.dp
            else (linePx(bodyStyle) * snippetMinLines).toDp() + if (labels.isEmpty()) 1.dp else linePx(smallStyle).toDp() + 13.dp
          }
          Row(Modifier.padding(top = if (compact) 2.dp else 0.dp).heightIn(min = room), verticalAlignment = if (compact) Alignment.CenterVertically else Alignment.Top) {
            Column(Modifier.weight(1f)) {
              if (subtitle != null) {
                Text(subtitle, style = bodyStyle, color = if (compact && !isUnread) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified, fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal, maxLines = lines, overflow = TextOverflow.Ellipsis)
              }
              if (snippet != null) Row {
                if (snippetIcon != null) Icon(snippetIcon, "Written by AI", Modifier.padding(top = 3.dp, end = 6.dp).size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                  snippet,
                  style = bodyStyle,
                  // Without a subject the text itself says that it is new.
                  color = snippetColor ?: if (isUnread && subtitle == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = if (wrap) Int.MAX_VALUE else snippetMaxLines,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(top = if (paper) 2.dp else 1.dp).atMostLines(if (wrap) Int.MAX_VALUE else snippetMaxLines, bodyStyle),
                )
              }
              if (labels.isNotEmpty() && !compact) {
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { labels.forEach { LabelPill(it) } }
              }
            }
            if (compact) labels.forEach { LabelPill(it, Modifier.padding(start = 8.dp)) }
            else if (isUnread) UnreadMark(unread, Modifier.padding(start = 12.dp, top = 2.dp))
          }
          if (!footer.isNullOrEmpty()) Text(footer, style = smallStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
          if (below != null) Box(Modifier.padding(top = 8.dp)) { below() }
        }
      }
      if (!LocalLastRow.current) HorizontalDivider(Modifier.padding(horizontal = 14.dp))
    }
  }
}

/** The height of one line of [style] in pixels, as Compose lays it out: line heights follow the font size, which Android scales less the larger it is. */
private fun Density.linePx(style: TextStyle): Int = ceil(style.fontSize.toPx() * (style.lineHeight.value / style.fontSize.value)).toInt()

/**
 * Every line of [evenLines] text is the style's line height, and [atMostLines] holds that for the phone's fonts for other
 * scripts too (Persian, Armenian), which are taller than Inter: rows stay equally tall whatever is written in them.
 */
private fun TextStyle.evenLines() = copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))

/** No taller than [lines] lines of [style]; what is over is shared between the space above and below. */
@Composable
private fun Modifier.atMostLines(lines: Int, style: TextStyle): Modifier = if (lines == Int.MAX_VALUE) this else layout { measurable, constraints ->
  val text = measurable.measure(constraints)
  val height = minOf(text.height, linePx(style) * lines)
  layout(text.width, height) { text.place(0, (height - text.height) / 2) }
}

@Composable
fun CocoListRow(
  title: String,
  time: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  unread: Int = 0,
  subtitle: String? = null,
  snippet: String? = null,
  snippetMaxLines: Int = 2,
  snippetMinLines: Int = 1,
  snippetColor: Color? = null,
  footer: String? = null,
  labels: List<String> = emptyList(),
  leading: (@Composable RowScope.() -> Unit)? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  onPress: (() -> Unit)? = null,
  wrap: Boolean = false,
  compact: Boolean = false,
  start: (@Composable () -> Unit)? = null,
) = CocoListRow(
  AnnotatedString(title), time, onClick, modifier, unread, subtitle?.let(::AnnotatedString), snippet?.let(::AnnotatedString),
  snippetMaxLines, snippetMinLines, snippetColor, footer, labels, leading, selected, onLongClick, onPress, wrap, compact, null, start,
)

/** A star to tap: filled when [starred], an outline otherwise. */
@Composable
fun StarButton(starred: Boolean, onToggle: () -> Unit) {
  IconButton(onClick = onToggle) {
    Icon(
      if (starred) Icons.Filled.Star else Icons.Outlined.StarBorder,
      if (starred) "Unstar" else "Star",
      tint = if (starred) CocoTheme.colors.star else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** The selection tick: a filled square with a check when [selected], an empty one otherwise. */
@Composable
fun TickBox(selected: Boolean, modifier: Modifier = Modifier) {
  Box(
    modifier.size(22.dp).clip(RoundedCornerShape(6.dp))
      .then(
        if (selected) Modifier.background(CocoTheme.colors.fill)
        else Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(6.dp)),
      ),
    contentAlignment = Alignment.Center,
  ) {
    if (selected) Icon(Icons.Filled.Check, "Selected", tint = CocoTheme.colors.onFill, modifier = Modifier.size(16.dp))
  }
}

/** A count as badges show it: up to 99, then "99+". */
fun countLabel(count: Int): String = if (count > 99) "99+" else count.toString()

/** What is new: a dot for one, the number for more. */
@Composable
fun UnreadMark(count: Int, modifier: Modifier = Modifier) {
  if (count <= 1) {
    Box(modifier.padding(top = 4.dp).size(10.dp).background(CocoTheme.colors.fill, CircleShape).semantics { contentDescription = "Unread" })
    return
  }
  Box(
    modifier.defaultMinSize(minWidth = 20.dp, minHeight = 20.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(countLabel(count), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
  }
}

/** A 16 dp icon before a row's title (pinned, starred …). */
@Composable
fun RowScope.RowMark(icon: ImageVector, description: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
  Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(16.dp))
  Spacer(Modifier.width(6.dp))
}

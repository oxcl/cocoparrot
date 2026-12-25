package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/**
 * An item as a card on the page: for lists whose items carry labels, facts or buttons, or stand between headings and forms.
 * A plain list of one kind is made of [CocoListRow]s. Everything in it is shown whole.
 *
 * [above] stands over the [title] (a pill saying what kind of thing it is), [chip] is a label after it, [time] stands at the
 * end of its line and [subtitle] under it. [snippet] and [body] (facts, pills) follow with the card's full width. [unread]
 * marks it with a dot. [start] is what stands at its beginning: a [CocoAvatar], an [IconTile]. [expansion] is what a card
 * opened in place shows below all that (fields, buttons); only the part above it reacts to [onClick], so a touch beside a
 * button doesn't close the card.
 *
 * A long-press calls [onLongClick]; in selection mode [selected] is true or false, as in [CocoListRow].
 */
@Composable
fun ItemCard(
  title: AnnotatedString,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  time: String = "",
  unread: Boolean = false,
  subtitle: String? = null,
  snippet: String? = null,
  snippetColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
  chip: String? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  start: (@Composable () -> Unit)? = null,
  above: (@Composable () -> Unit)? = null,
  body: (@Composable ColumnScope.() -> Unit)? = null,
  expansion: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val scheme = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val card = CocoTheme.colors.card
  Surface(
    modifier.fillMaxWidth(),
    shape = CocoTheme.cardShape,
    // Paler than a pill of the accent, which has to stay visible on it.
    color = if (selected == true) lerp(card, scheme.primaryContainer, 0.55f) else card,
    contentColor = scheme.onSurface,
    border = BorderStroke(1.dp, if (selected == true) scheme.primary else CocoTheme.colors.divider),
  ) {
    Column {
      Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        if (start != null || selected != null) {
          // The tick takes its place, so the text stays where it was.
          Box(Modifier.size(42.dp).align(Alignment.CenterVertically), contentAlignment = Alignment.Center) { if (selected != null) TickBox(selected) else start?.invoke() }
          Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
          if (above != null) Box(Modifier.padding(bottom = 6.dp)) { above() }
          Row {
            Column(Modifier.weight(1f)) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = type.titleMedium, modifier = Modifier.weight(1f, fill = false))
                if (chip != null) LabelPill(chip, Modifier.padding(start = 8.dp), Tones.Neutral)
              }
              if (subtitle != null) Text(subtitle, style = type.bodyMedium)
            }
            if (time.isNotEmpty()) Text(time, style = type.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp, top = 3.dp))
            if (unread) UnreadMark(1, Modifier.padding(start = 12.dp, top = 2.dp))
          }
          if (snippet != null) Text(snippet, style = type.bodyMedium, color = snippetColor, modifier = Modifier.padding(top = 2.dp))
          if (body != null) Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = body)
        }
      }
      if (expansion != null) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = expansion)
    }
  }
}

@Composable
fun ItemCard(
  title: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  time: String = "",
  unread: Boolean = false,
  subtitle: String? = null,
  snippet: String? = null,
  snippetColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
  chip: String? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  start: (@Composable () -> Unit)? = null,
  above: (@Composable () -> Unit)? = null,
  body: (@Composable ColumnScope.() -> Unit)? = null,
  expansion: (@Composable ColumnScope.() -> Unit)? = null,
) = ItemCard(AnnotatedString(title), onClick, modifier, time, unread, subtitle, snippet, snippetColor, chip, selected, onLongClick, start, above, body, expansion)

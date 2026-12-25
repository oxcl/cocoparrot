package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp

/** A lighter card on the page, with a thin border instead of a shadow. Touching and holding one that
 * can be tapped calls [onLongClick]. [accent] outlines it in the accent (chosen, important). */
@Composable
fun CocoCard(
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  onLongClick: (() -> Unit)? = null,
  accent: Boolean = false,
  color: Color = CocoTheme.colors.card,
  content: @Composable ColumnScope.() -> Unit,
) {
  val border = BorderStroke(if (accent) 1.5.dp else 1.dp, if (accent) MaterialTheme.colorScheme.primary else CocoTheme.colors.divider)
  val inside = @Composable { Column(content = content) }
  val tap = if (onClick == null) Modifier else Modifier.clip(CocoTheme.cardShape).combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
  Surface(modifier.fillMaxWidth().then(tap), shape = CocoTheme.cardShape, color = color, border = border, content = inside)
}

/** A [CocoCard] with room around its [content] and space between its parts: a block of facts, the fields of a form. */
@Composable
fun PaddedCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = CocoCard(modifier, onClick) {
  Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/**
 * One answer to a question that has only one: its [title], what it means in a sentence, a radio button. The chosen card is
 * outlined in the accent and shows its [content], if any. One that can't be chosen is flat and quiet and says why ([unavailable]).
 */
@Composable
fun ChoiceCard(
  title: String,
  text: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  unavailable: String? = null,
  content: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val enabled = unavailable == null
  CocoCard(
    modifier.clip(CocoTheme.cardShape).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
    accent = selected,
    color = if (enabled) CocoTheme.colors.card else MaterialTheme.colorScheme.background,
  ) {
    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      RadioButton(selected = selected, onClick = null, enabled = enabled)
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (unavailable != null) Text("Not available: $unavailable", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
        if (selected && content != null) Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
      }
    }
  }
}

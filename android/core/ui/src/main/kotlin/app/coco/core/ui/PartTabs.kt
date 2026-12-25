package app.coco.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Two or three parts of one thing, side by side. Not Material's PrimaryTabRow: in a dialog that measures itself again and again, without end. */
@Composable
fun <T> PartTabs(parts: List<Pair<T, String>>, current: T, onSelect: (T) -> Unit) = Row(Modifier.fillMaxWidth().selectableGroup()) {
  parts.forEach { (part, name) ->
    val on = part == current
    val line = if (on) MaterialTheme.colorScheme.primary else CocoTheme.colors.divider
    Text(
      name,
      Modifier.weight(1f).selectable(on, role = Role.Tab) { onSelect(part) }
        .drawBehind { val h = (if (on) 3.dp else 1.dp).toPx(); drawRect(line, Offset(0f, size.height - h), Size(size.width, h)) }
        .padding(horizontal = 4.dp, vertical = 14.dp),
      textAlign = TextAlign.Center,
      style = MaterialTheme.typography.titleSmall,
      color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

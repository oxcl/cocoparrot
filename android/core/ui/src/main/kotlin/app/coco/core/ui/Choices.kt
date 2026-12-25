package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

/** One of several short answers that are all in view; the chosen one is tinted and outlined in the accent. With [many], more than one can be chosen. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, many: Boolean = false) {
  val scheme = MaterialTheme.colorScheme
  Surface(
    onClick,
    modifier.semantics {
      role = if (many) Role.Checkbox else Role.RadioButton
      if (many) toggleableState = ToggleableState(selected) else this.selected = selected
    },
    enabled = enabled,
    shape = MaterialTheme.shapes.small,
    color = if (selected) scheme.primaryContainer else CocoTheme.colors.card,
    contentColor = if (!enabled) scheme.onSurfaceVariant else if (selected) scheme.onPrimaryContainer else scheme.onSurface,
    border = BorderStroke(1.dp, if (selected && enabled) scheme.primary else CocoTheme.colors.divider),
  ) {
    Box(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
      Text(label, style = MaterialTheme.typography.labelLarge)
    }
  }
}

/** Something added to a list of short things (a skill); a tap takes it out again, which [removeLabel] says. */
@Composable
fun RemovableChip(label: String, removeLabel: String, onRemove: () -> Unit) {
  Surface(onRemove, shape = MaterialTheme.shapes.small, color = CocoTheme.colors.card, border = BorderStroke(1.dp, CocoTheme.colors.divider)) {
    Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge)
      Icon(Icons.Outlined.Close, removeLabel, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** Chips or pills next to each other, wrapping onto as many lines as they need. */
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
  FlowRow(modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(4.dp)) { content() }

/** A choice from a few known answers (id and name), all in view. [selected] null: nothing chosen yet. */
@Composable
fun ChipChoice(label: String?, options: List<Pair<String, String>>, selected: String?, enabled: Boolean = true, onSelect: (String) -> Unit) {
  Column {
    if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 4.dp))
    ChipRow { options.forEach { (id, name) -> ChoiceChip(name, id == selected, { onSelect(id) }, enabled = enabled) } }
  }
}

/**
 * A field that isn't typed into: a tap opens a menu, a calendar, a list of months… It shows what is chosen, whole, or the
 * [placeholder]; [error] says under it what is wrong.
 */
@Composable
fun PickerField(
  value: String?,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  label: String? = null,
  placeholder: String = "Choose",
  enabled: Boolean = true,
  icon: ImageVector = Icons.Outlined.KeyboardArrowDown,
  error: String? = null,
) = Column(modifier.fillMaxWidth()) {
  val scheme = MaterialTheme.colorScheme
  Surface(onClick, Modifier.fillMaxWidth(), enabled = enabled, shape = MaterialTheme.shapes.medium, color = CocoTheme.colors.card, border = BorderStroke(1.dp, if (error != null) scheme.error else scheme.outline)) {
    Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Column(Modifier.weight(1f)) {
        if (label != null) Text(label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        Text(value ?: placeholder, color = if (value == null || !enabled) scheme.onSurfaceVariant else scheme.onSurface)
      }
      Icon(icon, null, tint = scheme.onSurfaceVariant)
    }
  }
  if (error != null) Text(error, Modifier.padding(start = 16.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.error)
}

/** One of many known answers, from a menu: [name] is how one is shown, [about] a small line under it there. */
@Composable
fun <T> MenuField(
  options: List<T>,
  selected: T?,
  onSelect: (T) -> Unit,
  name: (T) -> String,
  modifier: Modifier = Modifier,
  label: String? = null,
  placeholder: String = "Choose",
  enabled: Boolean = true,
  about: (T) -> String? = { null },
) {
  var open by remember { mutableStateOf(false) }
  Box(modifier) {
    PickerField(selected?.let(name), { open = true }, Modifier.semantics { role = Role.DropdownList }, label = label, placeholder = placeholder, enabled = enabled)
    DropdownMenu(open, { open = false }) {
      options.forEach { option ->
        DropdownMenuItem(
          text = {
            Column {
              Text(name(option))
              about(option)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
          },
          onClick = { open = false; onSelect(option) },
        )
      }
    }
  }
}

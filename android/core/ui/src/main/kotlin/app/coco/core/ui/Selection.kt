package app.coco.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * What is ticked in a list (DESIGN.md, "Selecting"). A long-press ticks the first item, which starts selection mode;
 * from then on a tap ticks or unticks, and unticking the last one ends it.
 */
@Stable
class ListSelection {
  var ids by mutableStateOf(emptySet<String>())
    private set

  /** Selection mode is on. */
  val active: Boolean get() = ids.isNotEmpty()

  operator fun contains(id: String) = id in ids

  /** What a row shows: ticked or not, or null (no tick at all) outside selection mode. */
  fun tick(id: String): Boolean? = if (active) id in ids else null

  fun toggle(id: String) {
    ids = if (id in ids) ids - id else ids + id
  }

  fun clear() {
    ids = emptySet()
  }

  /** The "All" button: ticks everything in the list, or unticks it when everything is ticked. */
  fun allAction(all: Collection<String>): SelectionAction {
    val everything = all.toSet()
    val full = ids.containsAll(everything)
    return SelectionAction(if (full) "None" else "All", Icons.Outlined.SelectAll) { ids = if (full) emptySet() else everything }
  }

  internal fun retain(present: Set<String>) {
    if (!present.containsAll(ids)) ids = ids intersect present
  }
}

/** The selection of a list showing the items [present]: what leaves the list is unticked, and Back ends selection mode. */
@Composable
fun rememberListSelection(present: Collection<String>, backEnabled: Boolean = true): ListSelection {
  val selection = remember { ListSelection() }
  LaunchedEffect(present) { selection.retain(present.toSet()) }
  BackHandler(enabled = backEnabled && selection.active) { selection.clear() }
  return selection
}

/** The title bar in selection mode: how many are ticked, in the middle, and Cancel in the accent. */
@Composable
fun SelectionTopBar(selection: ListSelection) = TopBar(
  navigation = { IconButton(onClick = selection::clear) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
  actions = { TextButton(onClick = selection::clear) { Text("Cancel") } },
) { Text("${selection.ids.size} selected", Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center) }

/** One button of a floating bar: what it does to the ticked rows of a list, or to the open item ([ItemActionBar]). A [rare] one goes under "More", a [danger] one (deleting) is red. */
data class SelectionAction(
  val label: String,
  val icon: ImageVector,
  val rare: Boolean = false,
  val danger: Boolean = false,
  val enabled: Boolean = true,
  val onClick: () -> Unit,
)

/**
 * The floating bar of a list in selection mode (it takes the place of the tab bar): an icon and a short label per
 * action, all of them visible at once, sharing the width equally. When they are many, the rare ones are in a menu
 * under "More".
 */
@Composable
fun SelectionBar(actions: List<SelectionAction>, modifier: Modifier = Modifier) {
  val (rare, shown) = actions.partition { it.rare && actions.size > 4 }
  FloatingBar(modifier) {
    shown.forEach { BarButton(it, Modifier.weight(1f)) }
    if (rare.isNotEmpty()) {
      var more by remember { mutableStateOf(false) }
      Box(Modifier.weight(1f)) {
        BarButton(SelectionAction("More", Icons.Outlined.MoreVert) { more = true }, Modifier.fillMaxWidth())
        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
          rare.forEach { a ->
            DropdownMenuItem(text = { Text(a.label) }, leadingIcon = { Icon(a.icon, null) }, enabled = a.enabled, onClick = { more = false; a.onClick() })
          }
        }
      }
    }
  }
}

@Composable
internal fun BarButton(a: SelectionAction, modifier: Modifier) {
  Column(
    modifier.clip(MaterialTheme.shapes.small).clickable(enabled = a.enabled, onClick = a.onClick).alpha(if (a.enabled) 1f else 0.4f).padding(vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    CompositionLocalProvider(LocalContentColor provides if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) {
      Icon(a.icon, null)
      BarLabel(a.label)
    }
  }
}

/** A word under an icon: with a large font and many buttons it gets smaller rather than cut. */
@Composable
internal fun BarLabel(text: String) {
  val style = MaterialTheme.typography.labelSmall
  Text(text, style = style, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp))
}

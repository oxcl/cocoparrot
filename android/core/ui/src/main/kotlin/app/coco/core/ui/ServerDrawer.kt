package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.core.model.SidebarGroup
import app.coco.core.model.SidebarResponse
import app.coco.core.model.SidebarView

/**
 * The drawer of every Coco app: the app's icon and name, then the server-defined groups and views (`GET …/views`) with
 * unread counts, and Settings pinned at the bottom. Apps supply the icon mapping and small extras:
 * - [dot]: a view drawn with a coloured dot instead of an icon (a label, a phone line), in the colour its pill has in
 *   the lists ([Tones.of] its name);
 * - [viewSubtitle] (a second line, e.g. a phone line's device) and [dimmed] (offline lines: a pale dot or icon, quiet text);
 * - [mark]: a small icon at the end of a view's row that says what kind it is (a SIM card of this phone, or one in the cloud), and in words;
 * - [emptyGroupText] for a group with no views, and [groupEnd] for rows of the app's own under one (add a SIM card);
 * - [headerActions] (e.g. mail's Smart / Accounts toggle) and [content], which replaces the groups when set
 *   (mail's Accounts tab).
 */
@Composable
fun ServerDrawer(
  sidebar: SidebarResponse?,
  selectedId: String?,
  onSelect: (SidebarView) -> Unit,
  onSettings: () -> Unit,
  subtitle: String? = null,
  icon: (SidebarView) -> ImageVector = CocoIcons::forView,
  dot: (SidebarView) -> Boolean = { it.tier },
  viewSubtitle: (SidebarView) -> String? = { null },
  dimmed: (SidebarView) -> Boolean = { !it.enabled },
  mark: (SidebarView) -> Pair<ImageVector, String>? = { null },
  emptyGroupText: (SidebarGroup) -> String? = { null },
  groupEnd: @Composable (SidebarGroup) -> Unit = {},
  headerActions: @Composable RowScope.() -> Unit = {},
  content: (@Composable ColumnScope.() -> Unit)? = null,
) {
  ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.background, drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)) {
    Column(Modifier.fillMaxHeight()) {
      Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        BrandName(Modifier.weight(1f), icon = 28.dp)
        headerActions()
      }
      if (!subtitle.isNullOrEmpty()) {
        Text(subtitle, Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.height(14.dp))
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        if (content != null) {
          content()
        } else {
          sidebar?.groups?.forEachIndexed { i, group ->
            if (i > 0) Spacer(Modifier.height(18.dp))
            if (group.name.isNotBlank()) DrawerHeading(group.name)
            if (group.views.isEmpty()) emptyGroupText(group)?.let {
              Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp, bottom = 8.dp))
            }
            group.views.forEach { v ->
              DrawerEntry(
                label = v.name,
                icon = icon(v),
                dot = if (dot(v)) Tones.of(v.name).dot else null,
                selected = v.id == selectedId,
                badge = v.badge,
                subtitle = viewSubtitle(v),
                dimmed = dimmed(v),
                mark = mark(v),
                onClick = { onSelect(v) },
              )
            }
            groupEnd(group)
          }
          if (sidebar == null) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
          }
        }
        Spacer(Modifier.height(8.dp))
      }
      Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { DrawerEntry("Settings", Icons.Outlined.Settings, selected = false, onClick = onSettings) }
    }
  }
}

@Composable
fun DrawerHeading(text: String) =
  Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
  )

/**
 * One drawer row: icon (or coloured [dot]), label (+ a small second line), count, [mark] (an icon and what it says). Also used for app-specific
 * rows (mail's accounts and folders). Touching and holding it copies [copies], if there is something to copy.
 */
@Composable
fun DrawerEntry(
  label: String,
  icon: ImageVector,
  selected: Boolean,
  onClick: () -> Unit,
  dot: Color? = null,
  badge: Int = 0,
  subtitle: String? = null,
  subtitleIsError: Boolean = false,
  dimmed: Boolean = false,
  indent: Dp = 0.dp,
  copies: String? = null,
  mark: Pair<ImageVector, String>? = null,
  trailing: (@Composable () -> Unit)? = null,
) {
  val copy = rememberCopy()
  Surface(
    shape = MaterialTheme.shapes.small,
    color = if (selected) CocoTheme.colors.quiet else Color.Transparent, // the accent is for what is to be done
    contentColor = if (dimmed && !selected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.fillMaxWidth().padding(start = indent, top = 1.dp, bottom = 1.dp).clip(MaterialTheme.shapes.small)
      .combinedClickable(onClick = onClick, onLongClickLabel = copies?.let { "Copy $it" }, onLongClick = copies?.let { { copy(it) } })
      .semantics { this.selected = selected },
  ) {
    Row(Modifier.heightIn(min = 46.dp).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(22.dp).alpha(if (dimmed) 0.5f else 1f), contentAlignment = Alignment.Center) {
        if (dot != null) Box(Modifier.size(12.dp).background(dot, CircleShape))
        else Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.width(14.dp))
      Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
        if (subtitle != null) {
          Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = if (subtitleIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      if (trailing != null) trailing()
      else if (badge > 0) Text(countLabel(badge), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
      if (mark != null) Icon(mark.first, mark.second, Modifier.padding(start = 10.dp).size(20.dp).alpha(if (dimmed) 0.5f else 1f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

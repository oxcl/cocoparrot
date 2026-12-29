package app.coco.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.core.items.TextFold

/**
 * One setting. The search finds it by its [title] and by [words], what else somebody might call it, and shows the setting
 * itself ([content]), to be changed right there. [own]: it brings its own card or title and isn't put on one. [found] off: only on its page (a preview).
 */
class Setting(
  val title: String,
  val words: String = "",
  val own: Boolean = false,
  val found: Boolean = true,
  val content: @Composable ColumnScope.() -> Unit,
)

/** Settings that belong together: a row on the settings page, whose [about] says what is behind it, and a page of their own. */
class SettingsGroup(val id: String, val title: String, val about: String, val icon: ImageVector, val settings: List<Setting>)

/**
 * The settings of an app: its [groups], each opening a page, and a search over every setting in them. [open]: the group shown
 * at first, by its id; Back then leaves. [end] stands under the groups (the account, about the app).
 */
@Composable
fun GroupedSettings(
  groups: List<SettingsGroup>,
  onBack: () -> Unit,
  title: String = "Settings",
  open: String? = null,
  snackbarHost: @Composable () -> Unit = {},
  end: @Composable ColumnScope.() -> Unit = {},
) {
  var shown by rememberSaveable { mutableStateOf(open) }
  var query by rememberSaveable { mutableStateOf("") }
  val kept = rememberSaveableStateHolder() // where the page was scrolled to
  val group = groups.firstOrNull { it.id == shown }
  if (group != null) {
    val back = { if (open == group.id) onBack() else shown = null }
    BackHandler(onBack = back)
    return FormScaffold(group.title, back, snackbarHost = snackbarHost) { SettingCards(group.settings) }
  }
  BackHandler(query.isNotEmpty()) { query = "" }
  kept.SaveableStateProvider("groups") {
    FormScaffold(title, onBack, snackbarHost = snackbarHost) {
      SearchInputBar(
        query, { query = it }, "Search settings", leading = { Icon(Icons.Outlined.Search, null, Modifier.padding(start = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        atBottom = true, side = 0.dp,
      )
      if (query.isBlank()) {
        CocoCard {
          groups.forEachIndexed { i, g ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 70.dp))
            GroupRow(g) { shown = g.id }
          }
        }
        end()
      } else {
        val found = findSettings(groups, query)
        if (found.isEmpty()) Text("No setting with that name.", Modifier.fillMaxWidth().padding(vertical = 40.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        found.forEach { (g, settings) ->
          key(g.id) {
            Text(g.title, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.titleSmall)
            SettingCards(settings)
          }
        }
      }
    }
  }
}

@Composable
private fun GroupRow(group: SettingsGroup, onOpen: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 14.dp, vertical = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    IconTile(group.icon)
    Column(Modifier.weight(1f)) {
      Text(group.title, style = MaterialTheme.typography.titleMedium)
      Text(group.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Each setting on a card. */
@Composable
private fun SettingCards(settings: List<Setting>) = settings.forEach { s ->
  key(s.title) { if (s.own) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { s.content(this) } else PaddedCard { s.content(this) } }
}

/** The settings [query] finds, by group: every word of it begins a word of the setting's title, its other words or its group's title. */
internal fun findSettings(groups: List<SettingsGroup>, query: String): List<Pair<SettingsGroup, List<Setting>>> {
  val wanted = words(query)
  if (wanted.isEmpty()) return emptyList()
  return groups.map { g ->
    g to g.settings.filter { s ->
      val names = words("${s.title} ${s.words} ${g.title}")
      s.found && wanted.all { w -> names.any { it.startsWith(w) } }
    }
  }.filter { it.second.isNotEmpty() }
}

private fun words(text: String) = TextFold.normalize(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/** The name of a setting over a control that has none itself (chips, a slider), with a [note] under it. */
@Composable
fun SettingTitle(title: String, note: String? = null) = Column {
  Text(title)
  if (note != null) SettingsNote(note)
}

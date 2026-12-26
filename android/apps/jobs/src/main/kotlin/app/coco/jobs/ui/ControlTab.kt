package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.IconTile
import app.coco.core.ui.PaddedCard
import app.coco.jobs.OpenAgents
import app.coco.jobs.OpenGuide
import app.coco.jobs.OpenHistory
import app.coco.jobs.OpenSearch
import app.coco.jobs.OpenSettings
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The Control tab: what the agents did, what they look for, who they are and what they are told; each on its own page. */
@Composable
fun ControlTab(go: (NavKey) -> Unit) {
  val control = LocalServer.current.control
  val latest by control.latest.collectAsStateWithLifecycle()
  val search by control.search.collectAsStateWithLifecycle()
  val agents by control.agents.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) {
    coroutineScope {
      launch { control.refreshLatest() }
      launch { control.refreshSearch() }
      launch { control.refreshAgents() }
    }
  }
  val time = use24Hour()

  ListScreen("Control", onBack = null, error) {
    item {
      Section(Icons.Outlined.History, "Activity", { go(OpenHistory) }) {
        val rows = latest?.activity.orEmpty().take(3)
        if (rows.isEmpty()) About("Everything you and the agents do is listed here, and most of it can be undone.")
        rows.forEachIndexed { i, row ->
          if (i > 0) HorizontalDivider()
          Column {
            Text(preview(row.summary, SHORT), style = MaterialTheme.typography.bodyMedium)
            Text(momentText(row.at, time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
    item {
      Section(Icons.Outlined.Search, "Search", { go(OpenSearch) }) {
        val on = search?.searches.orEmpty().filter { it.enabled }
        if (on.isEmpty()) About("Add what the agents look for. Until then they don't look for new jobs.")
        on.forEach { Text(searchTitle(it), style = MaterialTheme.typography.bodyMedium) }
      }
    }
    item {
      Section(Icons.Outlined.SmartToy, "Agents", { go(OpenAgents) }) {
        val live = agents?.agents.orEmpty().filter { it.revokedAt == null }
        if (live.isEmpty()) About("None yet. Make one and give its key to the assistant that will work for you.")
        live.forEach { a ->
          Column {
            Text(a.name, style = MaterialTheme.typography.titleSmall)
            Text(a.lastSeenAt?.let { "Last seen ${momentText(it, time)}" } ?: "Never seen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
    item { Section(Icons.AutoMirrored.Outlined.MenuBook, "Guide", { go(OpenGuide()) }) { About("What every agent reads before it starts, exactly as it reads it.") } }
    item { Section(Icons.Outlined.Settings, "Settings", { go(OpenSettings) }) { About("Website, your words for agents, phones, notifications and your account.") } }
  }
}

/** How much of a long text a menu card shows. */
private const val SHORT = 110

@Composable
private fun About(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Section(icon: ImageVector, title: String, onOpen: () -> Unit, content: @Composable ColumnScope.() -> Unit) = PaddedCard(onClick = onOpen) {
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    IconTile(icon)
    Text(title, style = MaterialTheme.typography.titleMedium)
  }
  content()
}

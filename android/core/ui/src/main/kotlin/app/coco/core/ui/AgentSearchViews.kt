package app.coco.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.core.search.AgentHit
import app.coco.core.search.AgentState

/** The row at the top of the search results that starts an agentic search. */
@Composable
fun AiSearchRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
  Column(modifier) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 10.dp)) {
      Row(Modifier.clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.padding(end = 12.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Search with AI", style = MaterialTheme.typography.titleSmall)
      }
    }
  }
}

/** A search that found nothing: "Nothing found", a [hint] and, with [onAi], the button to search with AI. */
@Composable
fun NothingFound(onAi: (() -> Unit)?, modifier: Modifier = Modifier, hint: String? = null) {
  Column(
    modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text("Nothing found", style = MaterialTheme.typography.titleMedium)
    if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    if (onAi != null) PrimaryButton(onAi, icon = Icons.Outlined.AutoAwesome) { Text("Search with AI") }
  }
}

/** A result's preview with what the search marked in it, started near the first mark so it shows. */
fun agentPreview(hit: AgentHit, color: androidx.compose.ui.graphics.Color, background: androidx.compose.ui.graphics.Color, prefix: String = ""): AnnotatedString {
  val (text, ranges) = snippetAround(hit.preview, hit.highlights.sortedBy { it.first })
  return highlighted(prefix + text, ranges.map { (it.first + prefix.length)..(it.last + prefix.length) }, color, background)
}

/**
 * The agentic search in place of the normal results ([state] isn't [AgentState.Idle]): the messages it finds, each drawn by
 * the app's [row], and nothing above them that could move them. What it is doing, and in the end what it says about them,
 * is in a bar at the bottom ([AgentBar]). [onStop] ends a run and keeps what it found; [onClose] goes back to the normal
 * results.
 */
@Composable
fun AgentResults(
  state: AgentState,
  onStop: () -> Unit,
  onClose: () -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
  row: @Composable (AgentHit) -> Unit,
) {
  // One node that stays while the run goes on, so a screen reader speaks each step, then the outcome.
  val status = when (state) {
    AgentState.Idle -> ""
    is AgentState.Running -> "Searching with AI. ${state.step}" + if (state.hits.isEmpty()) "" else ". ${state.hits.size} found so far"
    is AgentState.Done -> when (state.hits.size) {
      0 -> "The AI found no message that matches."
      1 -> "AI results: 1 message"
      else -> "AI results: ${state.hits.size} messages"
    }
    is AgentState.Failed -> state.message
  }
  var barHeight by remember { mutableIntStateOf(0) }
  val barSpace = with(LocalDensity.current) { barHeight.toDp() }
  Box(modifier.fillMaxSize()) {
    Box(
      Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = status
      },
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = aboveBar(PaddingValues(top = 4.dp, bottom = 4.dp + if (state is AgentState.Failed) 0.dp else barSpace))) {
      when (state) {
        AgentState.Idle -> Unit
        is AgentState.Running -> if (state.hits.isEmpty()) item(key = "none") { EmptyState("What the AI finds appears here.") }
        is AgentState.Done -> if (state.hits.isEmpty()) item(key = "none") { EmptyState("The AI found no message that matches.") }
        is AgentState.Failed -> item(key = "failed") {
          Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(state.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            if (state.canRetry) PrimaryButton(onRetry) { Text("Try again") }
            SecondaryButton(onClose) { Text("Show normal results") }
          }
        }
      }
      rowBlocks(state.hits, key = { it.item.key }) { row(it) }
    }
    if (state is AgentState.Running || state is AgentState.Done) {
      AgentBar(state, onStop, onClose, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarSpace.current).onSizeChanged { barHeight = it.height })
    }
  }
}

/**
 * The bar of an agentic search, just above the tabs: its step in small letters, with room for two lines so that it keeps its height, and Stop; then what
 * the AI says about its results, with a button that closes them. A very long text scrolls inside it.
 */
@Composable
private fun AgentBar(state: AgentState, onStop: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
  Surface(
    modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    shape = MaterialTheme.shapes.medium,
    color = CocoTheme.colors.bar,
    border = BorderStroke(1.dp, CocoTheme.colors.divider),
    shadowElevation = 3.dp,
  ) {
    Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      val quiet = MaterialTheme.colorScheme.onSurfaceVariant
      val small = MaterialTheme.typography.bodySmall
      val count = state.hits.size
      if (state is AgentState.Running) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        val threeLines = with(LocalDensity.current) { (MaterialTheme.typography.labelLarge.lineHeight.toPx() + 2 * small.lineHeight.toPx()).toDp() }
        Column(Modifier.weight(1f).heightIn(min = threeLines), verticalArrangement = Arrangement.Center) {
          Text(if (count == 0) "Searching with AI" else "Searching with AI · $count found", style = MaterialTheme.typography.labelLarge)
          Text(state.step, style = small, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onStop) { Text("Stop") }
      } else {
        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
          Text(if (count == 0) "AI results" else "AI results · $count found", style = MaterialTheme.typography.labelLarge)
          (state as? AgentState.Done)?.note?.let { Text(it, style = small, color = quiet) }
        }
        IconButton(onClose) { Icon(Icons.Outlined.Close, "Show normal results") }
      }
    }
  }
}

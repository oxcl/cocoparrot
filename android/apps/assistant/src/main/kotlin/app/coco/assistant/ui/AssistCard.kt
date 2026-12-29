package app.coco.assistant.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.assistant.call.CallState
import app.coco.assistant.call.Phase
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.Line
import app.coco.core.ui.BrandName
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton

/** The conversation as a chat, the voices as waves under it, and the buttons within the thumb's reach. */
@Composable
fun ColumnScope.AssistCard(
  state: CallState,
  levels: Levels,
  name: String,
  onMute: () -> Unit,
  onRetry: () -> Unit,
  onOpenCloud: () -> Unit,
  onOpenSettings: () -> Unit,
  onClose: () -> Unit,
  waves: Waves = rememberWaves(levels.takeIf { state.phase != Phase.Ended }),
) {
  Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    BrandName(Modifier.weight(1f), name = name)
    IconButton(onClose) { Icon(Icons.Outlined.Close, "Close") }
  }
  if (state.lines.isNotEmpty()) {
    Chat(state.lines, Modifier.weight(1f, fill = false))
  } else if (state.problem == null) {
    Text(
      if (state.phase == Phase.Ended) "Until next time" else "How can I help?",
      Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp),
      style = MaterialTheme.typography.headlineSmall,
      textAlign = TextAlign.Center,
    )
  }
  if (state.problem != null) {
    ProblemView(state.problem, Modifier.padding(top = 12.dp))
    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp)) { ProblemButton(state.problem, onRetry, onOpenCloud, onOpenSettings) }
    return
  }
  Box(Modifier.fillMaxWidth()) {
    if (state.phase != Phase.Ended) VoiceWaves(waves, floor = 62.dp, Modifier.matchParentSize()) // the button's upper edge
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Status(state, waves, name)
      Spacer(Modifier.height(if (state.phase == Phase.Ended) 20.dp else 84.dp))
      if (state.phase == Phase.Ended) PrimaryButton(onRetry, Modifier.fillMaxWidth(), icon = Icons.Outlined.Mic) { Text("Talk again") }
      else SecondaryButton(onMute, Modifier.fillMaxWidth(), icon = if (state.muted) Icons.Outlined.MicOff else Icons.Outlined.Mic) { Text(if (state.muted) "Unmute" else "Mute") }
    }
  }
}

@Composable
private fun Chat(lines: List<Line>, modifier: Modifier) {
  val scroll = rememberScrollState()
  // Follows the newest words, unless someone scrolled up to read.
  LaunchedEffect(scroll.maxValue) { if (!scroll.isScrollInProgress) scroll.animateScrollTo(scroll.maxValue) }
  Column(
    modifier.fillMaxWidth().animateContentSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) { lines.forEach { if (it.said.isNotEmpty()) LineView(it.mine, it.said, it.heard, it.stranger) } }
}

@Composable
private fun Status(state: CallState, waves: Waves, name: String) {
  val talks by remember(waves) { derivedStateOf { waves.coco > 0.5f && waves.level > 0.05f } }
  Text(
    when {
      state.phase == Phase.Ended -> "Not listening"
      state.muted -> "Muted"
      talks -> "$name is speaking"
      state.working -> "Working on it"
      state.phase == Phase.Connecting -> "Listening while I connect"
      else -> "Listening"
    },
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
  )
}

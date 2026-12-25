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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.assistant.call.CallState
import app.coco.assistant.call.Levels
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Simple
import app.coco.assistant.data.Role
import app.coco.core.ui.BrandName
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton

/** The conversation as a chat, the voices as waves under it, and the buttons within the thumb's reach. */
@Composable
fun ColumnScope.AssistCard(
  state: CallState,
  levels: Levels,
  onMute: () -> Unit,
  onInterrupt: () -> Unit,
  onAnswerNow: () -> Unit,
  onRetry: () -> Unit,
  onOpenApp: () -> Unit,
  onOpenSettings: () -> Unit,
  onClose: () -> Unit,
  waves: Waves = rememberWaves(levels.takeIf { state.phase != Phase.Ended }),
) {
  Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    BrandName(Modifier.weight(1f), name = "Coco")
    IconButton(onClose) { Icon(Icons.Outlined.Close, "Close") }
  }
  if (state.turns.isNotEmpty()) {
    Chat(state.turns, Modifier.weight(1f, fill = false))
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
    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp)) { ProblemButton(state.problem, onRetry, onOpenApp, onOpenSettings) }
    return
  }
  Box(Modifier.fillMaxWidth()) {
    if (state.phase != Phase.Ended) VoiceWaves(waves, floor = 62.dp, Modifier.matchParentSize()) // the buttons' upper edge
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Status(state, waves)
      state.simple?.let { SimpleNote(it) }
      Spacer(Modifier.height(if (state.phase == Phase.Ended) 20.dp else 84.dp))
      Buttons(state, onMute, onInterrupt, onAnswerNow, onRetry)
    }
  }
}

@Composable
private fun Chat(turns: List<CallState.Turn>, modifier: Modifier) {
  val scroll = rememberScrollState()
  // Follows the newest words, unless someone scrolled up to read.
  LaunchedEffect(scroll.maxValue) { if (!scroll.isScrollInProgress) scroll.animateScrollTo(scroll.maxValue) }
  Column(
    modifier.fillMaxWidth().animateContentSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) { turns.forEach { Bubble(it) } }
}

@Composable
internal fun ColumnScope.Bubble(turn: CallState.Turn) {
  val mine = turn.role == Role.User
  val scheme = MaterialTheme.colorScheme
  Surface(
    Modifier.align(if (mine) Alignment.End else Alignment.Start).padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp).widthIn(max = 480.dp),
    shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (mine) 18.dp else 6.dp, bottomEnd = if (mine) 6.dp else 18.dp),
    color = if (mine) CocoTheme.colors.mine else CocoTheme.colors.quiet,
    contentColor = if (mine) CocoTheme.colors.onMine else scheme.onSurface,
  ) { Text(turn.text, Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) }
}

@Composable
private fun Status(state: CallState, waves: Waves) {
  val cocoTalks by remember(waves) { derivedStateOf { waves.coco > 0.5f && waves.level > 0.05f } }
  Text(
    when {
      state.phase == Phase.Ended -> "Not listening"
      state.simple?.step == Simple.Step.Thinking -> "Thinking"
      cocoTalks || state.simple?.step == Simple.Step.Speaking -> "Coco is speaking"
      state.answering -> "Waiting for the answer"
      state.muted -> "Muted"
      state.phase == Phase.Connecting -> "Listening while I connect"
      else -> "Listening"
    },
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
  )
}

/** Why Coco sounds different. */
@Composable
private fun SimpleNote(simple: Simple) = Text(
  when {
    simple.note == Simple.Note.Again -> "I missed that, please say it again"
    simple.note == Simple.Note.NoVoice -> "This phone has no voice for that language"
    simple.until != null -> "Simple voice, the usual one is back ${at(simple.until, LocalContext.current)}"
    else -> "Simple voice"
  },
  Modifier.padding(top = 2.dp),
  style = MaterialTheme.typography.bodySmall,
  color = MaterialTheme.colorScheme.onSurfaceVariant,
  textAlign = TextAlign.Center,
)

@Composable
private fun Buttons(state: CallState, onMute: () -> Unit, onInterrupt: () -> Unit, onAnswerNow: () -> Unit, onRetry: () -> Unit) {
  if (state.phase == Phase.Ended) {
    PrimaryButton(onRetry, Modifier.fillMaxWidth(), icon = Icons.Outlined.Mic) { Text("Talk again") }
  } else {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (state.simple?.step == Simple.Step.Speaking) {
        SecondaryButton(onInterrupt, Modifier.weight(1f), icon = Icons.Outlined.Stop) { Text("Stop") }
      } else SecondaryButton(onMute, Modifier.weight(1f), icon = if (state.muted) Icons.Outlined.MicOff else Icons.Outlined.Mic) { Text(if (state.muted) "Unmute" else "Mute") }
      val busy = state.answering || state.simple?.step.let { it == Simple.Step.Thinking || it == Simple.Step.Speaking }
      PrimaryButton(onAnswerNow, Modifier.weight(1f), enabled = !busy) { Text("Answer now", maxLines = 1) }
    }
  }
}

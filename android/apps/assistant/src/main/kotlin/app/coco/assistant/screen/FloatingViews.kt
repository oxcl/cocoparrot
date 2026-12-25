package app.coco.assistant.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.coco.core.ui.BrandName
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import kotlinx.coroutines.flow.StateFlow

/** What Coco shows while another app is on the screen. [note]: the last of an answer, or why it has ended. [onStop] ends everything at once. */
data class Floating(val status: Status, val note: String? = null, val onOpen: () -> Unit, val onStop: () -> Unit) {
  enum class Status(val text: String) { Listening("Listening"), Muted("Muted"), Resting("Tap to talk"), Speaking("Speaking"), Working("Working"), Done("Done") }
}

@Composable internal fun StateFlow<Floating?>.state(): Floating? = collectAsState().let { it: State<Floating?> -> it.value }

/** Small, to be moved out of the way: tapping it opens Coco again, or has it listen again. */
@Composable
fun FloatingBar(floating: Floating, onDrag: (Float, Float) -> Unit) {
  val icon = when (floating.status) {
    Floating.Status.Listening -> Icons.Outlined.Mic
    Floating.Status.Muted, Floating.Status.Resting -> Icons.Outlined.MicOff
    Floating.Status.Speaking -> Icons.Outlined.GraphicEq
    Floating.Status.Working -> Icons.Outlined.AutoAwesome
    Floating.Status.Done -> Icons.Outlined.Check
  }
  Surface(
    Modifier.padding(8.dp).widthIn(max = 300.dp).pointerInput(Unit) {
      // The bar follows, so the finger stays where it is on it: what it is off by is how far to go.
      var held = Offset.Zero
      detectDragGestures(onDragStart = { held = it }) { change, _ ->
        change.consume()
        onDrag(change.position.x - held.x, change.position.y - held.y)
      }
    },
    shape = MaterialTheme.shapes.extraLarge,
    color = CocoTheme.colors.bar,
    contentColor = MaterialTheme.colorScheme.onSurface,
    shadowElevation = 6.dp,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Row(
        Modifier.weight(1f, fill = false).clickable(onClickLabel = if (floating.status == Floating.Status.Resting) "Talk to Coco" else "Open Coco", onClick = floating.onOpen).padding(start = 14.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column {
          Text(floating.status.text, style = MaterialTheme.typography.labelLarge)
          floating.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis) }
        }
      }
      if (floating.status == Floating.Status.Working) IconButton(floating.onStop) { Icon(Icons.Outlined.Stop, "Stop") }
      else IconButton(floating.onStop) { Icon(Icons.Outlined.Close, "Close Coco") }
    }
  }
}

/** Before something is done for good. What the phone knows for itself is there beside what the model says. */
@Composable
fun RequestCard(request: Request) {
  Surface(
    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
    shape = MaterialTheme.shapes.extraLarge,
    color = CocoTheme.colors.bar,
    contentColor = MaterialTheme.colorScheme.onSurface,
    shadowElevation = 8.dp,
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      BrandName(name = "Coco", icon = 20.dp, style = MaterialTheme.typography.labelLarge)
      Text("May Coco do this?", style = MaterialTheme.typography.titleMedium)
      if (request.what.isNotEmpty()) Text(request.what)
      Text(request.where, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      request.written?.let {
        // All of it can be read: it is what the user agrees to.
        Text("The text there: \"$it\"", Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium)
      }
      Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton({ request.answer(false) }, Modifier.weight(1f)) { Text("Don't") }
        PrimaryButton({ request.answer(true) }, Modifier.weight(1f)) { Text("Allow") }
      }
    }
  }
}

package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * What an app says before Android asks for something, or before one of its settings opens: what it is ([title]), and why the
 * app needs it ([text]). Nothing of Android's comes up before [onAllow]. For permissions use `rememberAccess` (core:onboarding).
 */
@Composable
fun AccessSheet(icon: ImageVector, title: String, text: String, button: String, onAllow: () -> Unit, onDismiss: () -> Unit) =
  QuestionSheet(title, text, button, onAllow, onDismiss, picture = { Icon(icon, null, Modifier.size(28.dp)) })

/**
 * What an app says about something it can do, but not yet: a small [demo] of it, what it is ([title], [text]), and what is missing
 * ([needs]), with the [button] that sets that up. Use `rememberFeature` (core:onboarding), which knows what is missing.
 */
@Composable
fun FeatureSheet(title: String, text: String, needs: String, button: String, onSetUp: () -> Unit, onDismiss: () -> Unit, demo: @Composable () -> Unit) =
  QuestionSheet(title, text, button, onSetUp, onDismiss, picture = {
    Surface(Modifier.fillMaxWidth(), shape = CocoTheme.cardShape, color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) {
      Box(Modifier.padding(16.dp), contentAlignment = Alignment.Center) { demo() }
    }
  }, more = needs)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuestionSheet(title: String, text: String, button: String, onYes: () -> Unit, onDismiss: () -> Unit, picture: @Composable () -> Unit, more: String? = null) {
  val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
    Column(
      Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      picture()
      Text(title, style = MaterialTheme.typography.titleLarge)
      Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (more != null) Text(more, style = MaterialTheme.typography.bodyMedium)
      PrimaryButton(onYes, Modifier.padding(top = 8.dp).fillMaxWidth()) { Text(button) }
      SecondaryButton({ scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } }, Modifier.fillMaxWidth()) { Text("Not now") }
    }
  }
}

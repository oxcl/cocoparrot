package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * What an app says before Android asks for something, or before one of its settings opens: what it is ([title]), and why the
 * app needs it ([text]). Nothing of Android's comes up before [onAllow]. For permissions use `rememberAccess` (core:onboarding).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccessSheet(icon: ImageVector, title: String, text: String, button: String, onAllow: () -> Unit, onDismiss: () -> Unit) {
  val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
    Column(
      Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(icon, null, Modifier.size(28.dp))
      Text(title, style = MaterialTheme.typography.titleLarge)
      Text(text, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      PrimaryButton(onAllow, Modifier.fillMaxWidth()) { Text(button) }
      SecondaryButton({ scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } }, Modifier.fillMaxWidth()) { Text("Not now") }
    }
  }
}

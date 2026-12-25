package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A message that says something didn't work: [CocoSnackbarHost] shows it with a mark in the error colour. */
private class Problem(override val message: String, override val actionLabel: String?, override val duration: SnackbarDuration) : SnackbarVisuals {
  override val withDismissAction = true
}

/** Shows [message], a [problem] or not, and waits until it is gone. */
suspend fun SnackbarHostState.showMessage(message: String, problem: Boolean = false, actionLabel: String? = null, duration: SnackbarDuration = SnackbarDuration.Long): SnackbarResult =
  if (problem) showSnackbar(Problem(message, actionLabel, duration)) else showSnackbar(message, actionLabel, duration = duration)

/** Where a screen's short messages show ("Marked as spam · Undo"): a white card with a thin border over the content. */
@Composable
fun CocoSnackbarHost(state: SnackbarHostState) = SnackbarHost(state) { data ->
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = CocoTheme.colors.card,
    border = BorderStroke(1.dp, CocoTheme.colors.divider),
    shadowElevation = 4.dp,
    modifier = Modifier.padding(12.dp).fillMaxWidth(),
  ) {
    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      if (data.visuals is Problem) Icon(Icons.Outlined.ErrorOutline, null, Modifier.padding(end = 12.dp).size(22.dp), tint = MaterialTheme.colorScheme.error)
      Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
      data.visuals.actionLabel?.let { TextButton(onClick = data::performAction) { Text(it) } }
      IconButton(onClick = data::dismiss) { Icon(Icons.Outlined.Close, "Dismiss", Modifier.size(20.dp)) }
    }
  }
}

/** "[message] · Undo" in the snackbar, replacing any snackbar already showing; [onUndo] if Undo was tapped. */
fun SnackbarHostState.showUndo(scope: CoroutineScope, message: String, onUndo: () -> Unit) {
  scope.launch {
    currentSnackbarData?.dismiss()
    if (showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) onUndo()
  }
}

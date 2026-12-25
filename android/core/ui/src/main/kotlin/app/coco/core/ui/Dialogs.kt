package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A question or a small form over the screen: [content] scrolls when it is long, [confirm] is the main button (none when null:
 * the content answers; [danger]: what can't be taken back) and [dismiss] or a tap outside leaves everything as it was.
 * Where [dismiss] is a second answer it has its own [onDismissButton], and only the tap outside and Back cancel. Before
 * deleting something, ask with [ConfirmDelete].
 */
@Composable
fun FormDialog(
  title: String,
  confirm: String?,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  dismiss: String = "Cancel",
  onDismissButton: () -> Unit = onDismiss,
  enabled: Boolean = true,
  danger: Boolean = false,
  content: @Composable ColumnScope.() -> Unit,
) = AlertDialog(
  onDismissRequest = onDismiss,
  title = { Text(title) },
  text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) },
  confirmButton = {
    if (confirm != null) {
      if (danger) SecondaryButton(onConfirm, enabled = enabled, danger = true) { Text(confirm) } else PrimaryButton(onConfirm, enabled = enabled) { Text(confirm) }
    }
  },
  dismissButton = { TextButton(onClick = onDismissButton) { Text(dismiss) } },
)

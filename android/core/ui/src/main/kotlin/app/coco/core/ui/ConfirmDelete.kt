package app.coco.core.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Asks before something is deleted for good: [title] names it or says how many, [text] what goes with it, [action] is the button. */
@Composable
fun ConfirmDelete(title: String, text: String, onDismiss: () -> Unit, action: String = "Delete", onConfirm: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { SecondaryButton({ onDismiss(); onConfirm() }, danger = true) { Text(action) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

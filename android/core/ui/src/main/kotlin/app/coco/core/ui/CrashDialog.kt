package app.coco.core.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import app.coco.core.common.CrashReporter

/** Shown on the launch after a crash so the details can be copied and shared. */
@Suppress("DEPRECATION") // LocalClipboardManager: the suspend Clipboard API is overkill for one copy
@Composable
fun CrashDialog(report: String, appName: String, onDismiss: () -> Unit) {
  val clipboard = LocalClipboardManager.current
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("$appName crashed last time") },
    text = {
      SelectionContainer {
        Text(report, style = MaterialTheme.typography.bodySmall, modifier = Modifier.verticalScroll(rememberScrollState()))
      }
    },
    confirmButton = {
      TextButton(onClick = {
        clipboard.setText(AnnotatedString(report))
        onDismiss()
      }) { Text("Copy details") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

/** Shows the newest unseen crash report once (call near the root of the main activity's content). */
@Composable
fun UnseenCrashDialog(appName: String) {
  val context = LocalContext.current
  var crash by remember { mutableStateOf(CrashReporter.takeUnseen(context)) }
  crash?.let { CrashDialog(it, appName, onDismiss = { crash = null }) }
}

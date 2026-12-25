package app.coco.core.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/** The browser downloads it, and Android asks before it installs. */
private fun get(context: Context, version: NewVersion) = try {
  context.startActivity(Intent(Intent.ACTION_VIEW, version.download.toUri()))
} catch (_: ActivityNotFoundException) {
  // No browser on this phone.
}

/** At the app's start: says that there is a newer version, once a week at most. */
@Composable
fun NewVersionDialog(appName: String) {
  val context = LocalContext.current
  val releases = remember { Releases.of(context) }
  var version by remember { mutableStateOf<NewVersion?>(null) }
  // Turning the phone neither asks again nor closes it.
  var open by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    version = releases.look()
    if (version != null && releases.takeTurnToAsk()) open = true
  }
  val new = version.takeIf { open } ?: return
  AlertDialog(
    onDismissRequest = { open = false },
    title = { Text("A new version is there") },
    text = { Text("$appName ${new.name} can be installed. What you have in the app stays.") },
    confirmButton = { TextButton({ open = false; get(context, new) }) { Text("Get it") } },
    dismissButton = { TextButton({ open = false }) { Text("Later") } },
  )
}

/** "About": the app's name and version, and whether there is a newer one; the same in every app. */
@Composable
fun AboutSection(appName: String, versionName: String, extra: @Composable ColumnScope.() -> Unit = {}) {
  val context = LocalContext.current
  val releases = remember { Releases.of(context) }
  var looks by remember { mutableStateOf(releases.looks) }
  val new = remember(looks) { releases.known() }
  SettingsSection("About") {
    Text("$appName $versionName", style = MaterialTheme.typography.bodyMedium)
    if (new != null) {
      SettingsNote("Version ${new.name} is there.")
      SecondaryButton({ get(context, new) }) { Text("Get it") }
    }
    if (releases.canLook) SwitchRow("Look for new versions", looks, { releases.looks = it; looks = it }, note = "Asks GitHub once a day.")
    extra()
  }
}

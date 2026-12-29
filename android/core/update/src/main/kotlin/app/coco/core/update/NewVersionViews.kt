package app.coco.core.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/** The browser downloads it, and Android asks before it installs. */
private fun get(context: Context, version: NewVersion) = open(context, version.download)

private fun open(context: Context, address: String) = try {
  context.startActivity(Intent(Intent.ACTION_VIEW, address.toUri()))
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

/** This version is of no use to the server ([why]): the way to a newer one, from where this one came from. */
@Composable
fun UpdatePage(appName: String, why: String, onLater: () -> Unit) {
  val context = LocalContext.current
  FormScaffold("Update $appName", onBack = null, bottomBar = {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      PrimaryButton({ open(context, Releases.of(context).download) }, Modifier.fillMaxWidth()) { Text("Get the new version") }
      TextButton(onLater) { Text("Not now") }
    }
  }) {
    Text(why, style = MaterialTheme.typography.bodyLarge)
    Text("Until then the app works with what is on this phone. Nothing is lost.", color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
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

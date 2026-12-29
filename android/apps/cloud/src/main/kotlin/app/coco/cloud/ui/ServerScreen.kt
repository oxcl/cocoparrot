package app.coco.cloud.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.CloudApp
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.Working
import app.coco.core.common.copyToClipboard
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow
import kotlinx.coroutines.launch

/** Where the server is, its version, what it has a place for, and whose account it is on. */
@Composable
fun ServerScreen(app: CloudApp, onBack: () -> Unit) {
  val state by app.server.state.collectAsStateWithLifecycle()
  val cloudflare by app.cloudflare.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  LaunchedEffect(Unit) { app.server.check() }
  FormScaffold("Server", onBack) {
    state.step?.let { Working(it) }
    state.error?.let { SettingsNote(it, error = true) }
    SettingsSection("Your server") {
      val address = state.known.address ?: CocoAuth.account.run { servers.serverUrl.removeSuffix("/$place") }
      Text(address, style = MaterialTheme.typography.bodyLarge)
      SettingsNote("The apps ask for this address when you sign in without Coco Cloud, on another phone for example.")
      TextButton({ copyToClipboard(context, address) }) { Text("Copy the address") }
    }
    SettingsSection("Version") {
      val info = state.info
      Text(
        when {
          info == null -> "Your server doesn't answer right now."
          state.outdated -> "Version ${info.server}. A newer one is there: ${state.newest}."
          state.newest != null -> "Version ${info.server}, the newest"
          else -> "Version ${info.server}"
        },
        style = MaterialTheme.typography.bodyLarge,
      )
      if (cloudflare.account == null) SettingsNote("To update your server, Coco Cloud has to be signed in to the Cloudflare account it is on.")
      else {
        if (state.outdated && !state.busy) PrimaryButton(app.server::update, Modifier.fillMaxWidth()) { Text("Update your server") }
        SwitchRow("Update by itself", state.known.updatesItself, app.server::setUpdatesItself, note = "If a new version doesn't work, the one before comes back.")
      }
    }
    if (cloudflare.account != null) state.info?.files?.takeIf { it.isNotEmpty() }?.let { files ->
      SettingsSection("Files") {
        SwitchRow("Keep files", files.values.all { it }, { if (!state.busy) app.server.keepFiles(it) }, note = "For the files of your jobs, and the pictures in your mails.")
        SettingsNote("They are kept in R2, Cloudflare's file storage. It is free for 10 GB, but Cloudflare asks for a card before you can use it.")
      }
    }
    CloudflareSection(app)
  }
}

@Composable
private fun CloudflareSection(app: CloudApp) {
  val state by app.cloudflare.state.collectAsStateWithLifecycle()
  val browser = cloudBrowser()
  val scope = rememberCoroutineScope()
  var leaving by remember { mutableStateOf(false) }
  SettingsSection("Cloudflare") {
    state.error?.let { SettingsNote(it, error = true) }
    val account = state.account
    if (account == null) {
      if (state.ended) SettingsNote("Cloudflare ended the sign-in. Your apps go on syncing.")
      PrimaryButton({ app.cloudflare.signIn(browser) }, Modifier.fillMaxWidth()) { Text("Sign in with Cloudflare") }
    } else {
      Text(account.name, style = MaterialTheme.typography.bodyLarge)
      SettingsNote("Your server is on this account.")
      TextButton({ leaving = true }) { Text("Sign out of Cloudflare") }
    }
  }
  if (leaving) AlertDialog(
    onDismissRequest = { leaving = false },
    title = { Text("Sign out of Cloudflare?") },
    text = { Text("Your apps go on syncing and nothing is deleted. Your server just isn't kept up to date until you sign in again.") },
    confirmButton = { TextButton({ leaving = false; scope.launch { app.cloudflare.signOut() } }) { Text("Sign out") } },
    dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } },
  )
}

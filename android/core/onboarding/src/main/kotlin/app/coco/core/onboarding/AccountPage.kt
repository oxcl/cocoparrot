package app.coco.core.onboarding

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.AiScreen
import app.coco.core.auth.AccountState
import app.coco.core.cloud.CloudState
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.cloudBrowser
import app.coco.core.cloud.ownServer
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection

/**
 * Everything the first start asked, to be changed later: the account and its devices, the person's own server and its updates,
 * AI, and how notifications arrive. The same page in every app, one destination, opened from SyncRow in Settings. [onSignOut],
 * [what] and [unsent] as in [CocoAccountScreen].
 */
@Composable
fun AccountPage(onboarding: Onboarding, onBack: () -> Unit, onSignOut: suspend (remove: Boolean) -> Unit, what: String? = null, unsent: suspend () -> Boolean = { false }) {
  val sync = CloudSync.sharedOrNull
  val account = CocoAuth.account
  var page by rememberSaveable { mutableStateOf<String?>(null) }
  val home: () -> Unit = { page = null }
  BackHandler(page != null) { sync?.dismiss(); home() }

  val signedIn by account.state.collectAsStateWithLifecycle()
  val access = sync?.state?.collectAsStateWithLifecycle()?.value?.access

  when (page) {
    SYNC -> return SetUpServer(onboarding, sync!!, onBack = home, onDone = home)
    AI -> return AiScreen(sync!!, onboarding.ai!!, onBack = { sync.dismiss(); home() }, onDone = home)
  }
  CocoAccountScreen(
    account, onBack, onSignOut, what,
    ownServer = ownServer(sync),
    hasPassword = access == null || access.tookOver,
    unsent = unsent,
    title = "Account and sync",
    more = {
      if (sync != null && access == null && (signedIn as? AccountState.SignedIn)?.user?.kind == "owner") LookAfterServer { page = SYNC }
      if (onboarding.ai != null && sync != null) AiSection(sync, onboarding.ai) { page = AI }
      if (onboarding.files != null && sync != null && access != null) {
        val state by sync.state.collectAsStateWithLifecycle()
        val browser = cloudBrowser()
        FilesSection(state, onboarding.files, onTurnOn = { sync.keepFiles(browser) }, onStop = sync::stopWaiting)
      }
      if (onboarding.notifications != null && account.isSignedIn) NotificationSettingsSection(onboarding.notifications)
    },
    signedOut = {
      if (sync == null || onboarding.syncs == null) LaunchedEffect(Unit) { onBack() }
      else PaddedCard {
        Text("Sync is off", style = MaterialTheme.typography.bodyLarge)
        SettingsNote("Everything is on this phone alone. Turn it on to have ${onboarding.syncs} on your other phones and in the browser.")
        onboarding.serverNote?.let { SettingsNote(it) }
        PrimaryButton({ page = SYNC }, Modifier.fillMaxWidth()) { Text("Set up sync") }
      }
    },
  )
}

/** For the owner of a server that was set up by hand: the app can keep it up to date from now on. */
@Composable
private fun LookAfterServer(onOpen: () -> Unit) = SettingsSection("Your server") {
  SettingsNote("The app can keep your server up to date by itself. Your data and its address stay as they are.")
  PrimaryButton(onOpen) { Text("Sign in with Cloudflare") }
}

/** Files take a card at Cloudflare, so they are apart from the server, and what they are for and cost is said before. */
@Composable
internal fun FilesSection(state: CloudState, about: String, onTurnOn: () -> Unit, onStop: () -> Unit) {
  val on = state.files ?: return
  SettingsSection("Files") {
    Text(if (on) "On" else "Off", style = MaterialTheme.typography.bodyLarge)
    SettingsNote(about)
    if (on) return@SettingsSection
    // What is being done, and what went wrong, is said under "Your server".
    if (state.waiting) TextButton(onStop) { Text("Cancel") }
    else PrimaryButton(onTurnOn, enabled = !state.busy) { Text("Turn on files") }
    state.error?.let { SettingsNote(it, error = true) }
  }
}

@Composable
private fun AiSection(sync: CloudSync, does: String, onOpen: () -> Unit) {
  val state by sync.state.collectAsStateWithLifecycle()
  SettingsSection("AI") {
    // Set up on a server by an app; one that somebody deployed by hand is set there.
    if (state.access == null) {
      SettingsNote(if (CocoAuth.account.isSignedIn) "Set on the server you signed in to." else "AI $does. It needs a server: set up sync first.")
      return@SettingsSection
    }
    PaddedCard(onClick = onOpen) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(when (val ai = state.ai) { null, AiChoice.Off -> "Off"; AiChoice.Cloudflare -> "Cloudflare's AI"; is AiChoice.Own -> ai.host }, style = MaterialTheme.typography.bodyLarge)
          SettingsNote(when (val ai = state.ai) { is AiChoice.Own -> ai.model; else -> "AI $does." })
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

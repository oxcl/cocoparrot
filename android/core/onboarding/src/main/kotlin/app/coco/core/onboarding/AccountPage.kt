package app.coco.core.onboarding

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import app.coco.core.cloud.CloudSync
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

  when (page) {
    SYNC -> return SetUpServer(onboarding, sync!!, onBack = home, onDone = home)
    AI -> return AiScreen(sync!!, onboarding.ai!!, onBack = { sync.dismiss(); home() }, onDone = home)
  }
  CocoAccountScreen(
    account, onBack, onSignOut, what,
    ownServer = ownServer(sync),
    unsent = unsent,
    title = "Account and sync",
    more = {
      if (onboarding.ai != null && sync != null) AiSection(sync, onboarding.ai) { page = AI }
      if (onboarding.notifications != null && account.isSignedIn) NotificationSettingsSection(onboarding.notifications)
    },
    signedOut = {
      if (sync == null || onboarding.syncs == null) LaunchedEffect(Unit) { onBack() }
      else PaddedCard {
        Text(if (onboarding.needsServer != null) "No server yet" else "Sync is off", style = MaterialTheme.typography.bodyLarge)
        SettingsNote(onboarding.needsServer ?: "Everything is on this phone alone. Turn it on to have ${onboarding.syncs} on your other phones and in the browser.")
        PrimaryButton({ page = SYNC }, Modifier.fillMaxWidth()) { Text(if (onboarding.needsServer != null) "Set up a server" else "Set up sync") }
      }
    },
  )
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

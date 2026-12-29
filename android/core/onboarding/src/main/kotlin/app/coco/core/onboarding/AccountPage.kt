package app.coco.core.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CLOUD
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.openCloud
import app.coco.core.cloud.ownServer
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection

/**
 * Everything the first start asked, to be changed later: the account and its devices, the person's own server and its updates,
 * AI, and how notifications arrive. The same page in every app, one destination, opened from CloudRow in Settings; without an account it is the page that offers Coco Cloud. [onSignOut],
 * [what] and [unsent] as in [CocoAccountScreen].
 */
@Composable
fun AccountPage(onboarding: Onboarding, onBack: () -> Unit, onSignOut: suspend (remove: Boolean) -> Unit, what: String? = null, unsent: suspend () -> Boolean = { false }) {
  val sync = CloudSync.sharedOrNull
  val account = CocoAuth.account
  val signedIn by account.state.collectAsStateWithLifecycle()
  val access = sync?.state?.collectAsStateWithLifecycle()?.value?.access
  if (signedIn !is AccountState.SignedIn && sync != null && onboarding.syncs != null) {
    val leave = { sync.dismiss(); onBack() }
    BackHandler(onBack = leave)
    return CloudOf(onboarding, sync, onBack = leave, onDone = {})
  }
  CocoAccountScreen(
    account, onBack, onSignOut, what,
    ownServer = ownServer(sync),
    hasPassword = access?.hasPassword != false,
    unsent = unsent,
    title = CLOUD,
    more = {
      if (onboarding.ai != null && sync != null) AiSection(sync, onboarding.ai)
      if (onboarding.files != null && sync != null) {
        val state by sync.state.collectAsStateWithLifecycle()
        FilesSection(state.info?.files?.get(account.app), onboarding.files)
      }
      if (onboarding.notifications != null && account.isSignedIn) NotificationSettingsSection(onboarding.notifications)
    },
  )
}

/** Files take a card at Cloudflare, so they are apart from the server, and what they are for and cost is said before. */
@Composable
internal fun FilesSection(on: Boolean?, about: String) {
  if (on == null) return
  val context = LocalContext.current
  SettingsSection("Files") {
    Text(if (on) "On" else "Off", style = MaterialTheme.typography.bodyLarge)
    SettingsNote(about)
    if (!on) PrimaryButton({ openCloud(context, CocoCloud.SERVER) }) { Text("Turn on in Coco Cloud") }
  }
}

/** What is chosen in Coco Cloud, for all apps on the server, and the way there. */
@Composable
private fun AiSection(sync: CloudSync, does: String) {
  val state by sync.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  LifecycleResumeEffect(sync) {
    sync.check()
    onPauseOrDispose {}
  }
  SettingsLink("AI", onOpen = { openCloud(context, CocoCloud.AI) }) {
    state.ai?.let { Text(if (it.text) "On" else "Off", style = MaterialTheme.typography.bodyLarge) }
    SettingsNote("AI $does. It is set in Coco Cloud, for all Coco apps.")
  }
}

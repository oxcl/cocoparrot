package app.coco.push.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.Tones
import app.coco.core.update.AboutSection
import app.coco.push.BuildConfig
import app.coco.push.PushApp
import app.coco.push.PushBrand
import app.coco.push.data.ReceivedApp
import kotlinx.coroutines.launch

/** The app's one page: whether it receives, how, and for which apps. */
@Composable
fun HomeScreen(app: PushApp, onSetUp: () -> Unit, onAccount: () -> Unit) {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val apps by app.apps.apps.collectAsStateWithLifecycle()
  SettingsScaffold(onBack = null, title = PushBrand.appName) {
    when (val a = account) {
      is AccountState.SignedOut -> {
        if (a.ended != null) {
          NoticeCard("Your apps get no notifications", text = "Coco Push was signed out. Sign in again and they come back by themselves.", tone = Tones.Amber, action = "Sign in", onAction = onSetUp)
        } else {
          Text("One app that receives notifications for all the others, so that they don't each stay connected.", style = MaterialTheme.typography.bodyLarge)
          NoticeCard("It needs a server of yours", text = "The app sets it up on your Cloudflare account. A free one is enough.", action = "Set up", onAction = onSetUp)
        }
      }
      is AccountState.SignedIn -> {
        AppsSection(apps)
        TestSection(app)
        NotificationSettingsSection(
          "How this phone hears about new notifications.",
          summaries = mapOf("fcm" to "Messages come through Google, right away and with the least battery. Google sees when one arrives, but can't read it."),
        )
        FirebaseSection(app)
      }
    }
    if (account is AccountState.SignedOut) AppsSection(apps)
    if (account is AccountState.SignedIn) CocoAccountRow(CocoAuth.account, onAccount)
    AboutSection(PushBrand.appName, BuildConfig.VERSION_NAME)
  }
}

@Composable
private fun AppsSection(apps: List<ReceivedApp>) {
  val packages = LocalContext.current.packageManager
  SettingsSection("Apps") {
    if (apps.isEmpty()) SettingsNote("None yet. In an app's settings, under Notifications, choose Coco Push.")
    // An app can have several, one for each account in it.
    apps.groupBy { it.packageName }.forEach { (name, of) ->
      val label = remember(name) { runCatching { packages.getApplicationInfo(name, 0).loadLabel(packages).toString() }.getOrDefault(name) }
      Text(AnnotatedString(label), style = MaterialTheme.typography.bodyLarge)
      if (of.any { it.address == null }) SettingsNote("Waiting until Coco Push is set up and online.")
    }
  }
}

@Composable
private fun TestSection(app: PushApp) {
  val scope = rememberCoroutineScope()
  var said by remember { mutableStateOf<String?>(null) }
  SettingsSection("Try it") {
    SecondaryButton({
      scope.launch { said = runCatching { app.api.test() }.fold({ "Sent. A notification should come in a moment." }, { it.message ?: "That didn't work." }) }
    }) { Text("Send a test notification") }
    said?.let { SettingsNote(it) }
  }
}

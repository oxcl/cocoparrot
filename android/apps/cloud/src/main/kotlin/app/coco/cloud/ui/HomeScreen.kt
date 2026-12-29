package app.coco.cloud.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.BuildConfig
import app.coco.cloud.CloudApp
import app.coco.cloud.CloudBrand
import app.coco.core.alarm.AlarmSettingsSection
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.update.AboutSection
import kotlinx.coroutines.launch

/** What the pages of the server are called, and how to get there. */
class ServerPages(val apps: () -> Unit, val ai: () -> Unit, val server: () -> Unit)

/** Whether alarms can ring, the person's server and what is set on it, and how notifications arrive. */
@Composable
fun HomeScreen(app: CloudApp, onSignIn: () -> Unit, onAccount: () -> Unit, pages: ServerPages) {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  SettingsScaffold(onBack = null, title = CloudBrand.appName) {
    AlarmSettingsSection()
    when (val now = account) {
      is AccountState.SignedIn -> {
        ServerLinks(app, pages)
        AppsHere(app)
        NotificationSettingsSection(
          "How this phone hears about new notifications, for all apps.",
          summaries = mapOf("fcm" to "Messages come through Google, right away and with the least battery. Google sees when one arrives, but can't read it."),
        )
        FirebaseSection(app)
        TestSection(app)
        CocoAccountRow(CocoAuth.account, onAccount)
      }
      is AccountState.SignedOut -> {
        NoServer(app, now.ended != null, onSignIn)
        AppsHere(app)
      }
    }
    AboutSection(CloudBrand.appName, BuildConfig.VERSION_NAME)
  }
}

@Composable
private fun ServerLinks(app: CloudApp, pages: ServerPages) {
  val state by app.server.state.collectAsStateWithLifecycle()
  SettingsLink("Apps", pages.apps) {
    state.info?.apps?.let { apps -> Text(apps.values.count { it.on }.let { if (it == apps.size) "All are on" else "$it of ${apps.size} are on" }, style = MaterialTheme.typography.bodyLarge) }
    SettingsNote("What your server does for you.")
  }
  SettingsLink("AI", pages.ai) {
    state.ai?.let { Text(nameOf(it.text, state.info?.ai?.text), style = MaterialTheme.typography.bodyLarge) }
    SettingsNote("Translates, searches and answers in your Coco apps.")
  }
  SettingsLink("Server", pages.server) {
    Text(state.step ?: if (state.outdated) "A new version is there" else state.info?.let { "Version ${it.server}" } ?: "No answer right now", style = MaterialTheme.typography.bodyLarge)
    SettingsNote("Its address, updates, files and your Cloudflare account.")
  }
}

/** Nobody is signed in: the way to a server, or to the one they have. */
@Composable
private fun NoServer(app: CloudApp, ended: Boolean, onSignIn: () -> Unit) {
  val cloudflare by app.cloudflare.state.collectAsStateWithLifecycle()
  val server by app.server.state.collectAsStateWithLifecycle()
  val browser = cloudBrowser()
  SettingsSection("Your server") {
    Text(
      if (ended) "Coco Cloud was signed out, so your apps get no notifications. Sign in again and they come back by themselves."
      else "One server of your own, for all your Coco apps: your data on every phone, notifications and AI. It is on your own Cloudflare account, and a free one is enough.",
      style = MaterialTheme.typography.bodyLarge,
    )
    (cloudflare.error ?: server.error)?.let { SettingsNote(it, error = true) }
    val account = cloudflare.account
    if (account == null) PrimaryButton({ app.cloudflare.signIn(browser) }, Modifier.fillMaxWidth()) { Text("Sign in with Cloudflare") }
    else {
      SettingsNote("Signed in to Cloudflare as ${account.name}.")
      PrimaryButton(app.server::setUp, Modifier.fillMaxWidth()) { Text(if (ended) "Sign in to your server" else "Set up your server") }
    }
    TextButton(onSignIn) { Text("I have a server already") }
  }
}

@Composable
private fun TestSection(app: CloudApp) {
  val scope = rememberCoroutineScope()
  var said by remember { mutableStateOf<String?>(null) }
  SettingsSection("Try it") {
    SecondaryButton({
      scope.launch { said = runCatching { app.api.test() }.fold({ "Sent. A notification should come in a moment." }, { it.message ?: "That didn't work." }) }
    }) { Text("Send a test notification") }
    said?.let { SettingsNote(it) }
  }
}

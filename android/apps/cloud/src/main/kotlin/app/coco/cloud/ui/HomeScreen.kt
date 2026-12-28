package app.coco.cloud.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.BuildConfig
import app.coco.cloud.CloudApp
import app.coco.cloud.CloudBrand
import app.coco.core.alarm.AlarmSettingsSection
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.ownServer
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.update.AboutSection
import kotlinx.coroutines.launch

/** The app's one page: whether alarms can ring, the Cloudflare account, AI, which apps use them, and how notifications arrive. */
@Composable
fun HomeScreen(app: CloudApp, onSignIn: () -> Unit, onAccount: () -> Unit, onAi: () -> Unit) {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  SettingsScaffold(onBack = null, title = CloudBrand.appName) {
    AlarmSettingsSection()
    CloudflareSection(app)
    AiSection(onAi)
    AppsSection(app)
    if (account is AccountState.SignedIn) {
      NotificationSettingsSection(
        "How this phone hears about new notifications, for all apps.",
        summaries = mapOf("fcm" to "Messages come through Google, right away and with the least battery. Google sees when one arrives, but can't read it."),
      )
      FirebaseSection(app)
      TestSection(app)
      CocoAccountRow(CocoAuth.account, onAccount)
    } else NoNotifications(app, (account as AccountState.SignedOut).ended != null, onSignIn)
    AboutSection(CloudBrand.appName, BuildConfig.VERSION_NAME)
  }
}

@Composable
private fun CloudflareSection(app: CloudApp) {
  val state by app.cloudflare.state.collectAsStateWithLifecycle()
  val browser = cloudBrowser()
  val scope = rememberCoroutineScope()
  var leaving by remember { mutableStateOf(false) }
  SettingsSection("Cloudflare") {
    val on = state.account
    if (on == null) {
      Text(
        if (state.ended) "Cloudflare ended the sign-in. Your apps go on syncing, but their servers aren't kept up to date."
        else "Servers of your own, for all your Coco apps. Sign in once, and every app can use it. A free account is enough.",
        style = MaterialTheme.typography.bodyLarge,
      )
      state.error?.let { SettingsNote(it, error = true) }
      PrimaryButton({ app.cloudflare.signIn(browser) }, Modifier.fillMaxWidth()) { Text("Sign in with Cloudflare") }
      return@SettingsSection
    }
    Text(on.name, style = MaterialTheme.typography.bodyLarge)
    SettingsNote("Your apps' servers are on this account.")
    ownServer(CloudSync.shared)?.let { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { it() } }
    TextButton({ leaving = true }) { Text("Sign out of Cloudflare") }
  }
  if (leaving) AlertDialog(
    onDismissRequest = { leaving = false },
    title = { Text("Sign out of Cloudflare?") },
    text = { Text("Your apps go on syncing and nothing is deleted. Their servers just aren't kept up to date until you sign in again.") },
    confirmButton = { TextButton({ leaving = false; scope.launch { app.cloudflare.signOut() } }) { Text("Sign out") } },
    dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } },
  )
}

/** What answers the AI features of all apps, once there is a server it can be set on. */
@Composable
private fun AiSection(onOpen: () -> Unit) {
  val state by CloudSync.shared.state.collectAsStateWithLifecycle()
  if (state.access == null) return
  SettingsLink("AI", onOpen) {
    state.ai?.let { Text((it.text ?: AiChoice.Off).title, style = MaterialTheme.typography.bodyLarge) }
    SettingsNote(listOfNotNull("Translates, searches and answers in your Coco apps.", state.ai?.voice?.let { "Voice to text: ${it.title}." }, state.ai?.search?.let { "Web search: ${it.title}." }, state.ai?.decide?.let { "Decision model: ${it.title}." }).joinToString(" "))
  }
}

@Composable
private fun NoNotifications(app: CloudApp, ended: Boolean, onSignIn: () -> Unit) {
  val cloud by app.cloudflare.state.collectAsStateWithLifecycle()
  val own by CloudSync.shared.state.collectAsStateWithLifecycle()
  SettingsSection("Notifications") {
    SettingsNote(if (ended) "Coco Cloud was signed out, so your apps get none. Turn them on again and they come back by themselves." else "Coco Cloud can receive the notifications of all your apps, so that they don't each stay connected.")
    own.error?.let { SettingsNote(it, error = true) }
    if (cloud.account != null) SecondaryButton({ app.cloudflare.setUpOwn() }) { Text("Turn on notifications") }
    else TextButton(onSignIn) { Text("I have a server already") }
  }
}

/** Every app that asked for something: to sync, to be received for, to be rung for. */
@Composable
private fun AppsSection(app: CloudApp) {
  val received by app.apps.apps.collectAsStateWithLifecycle()
  val cloud by app.cloudflare.state.collectAsStateWithLifecycle()
  val rung by app.reminders.apps.collectAsStateWithLifecycle()
  SettingsSection("Apps") {
    val names = (cloud.apps + rung + received.map { it.packageName }).toSortedSet()
    if (names.isEmpty()) SettingsNote("None yet. A Coco app shows up here once it has a reminder or turns on Coco Cloud.")
    names.forEach { name ->
      // An app can have several, one for each account in it.
      val addresses = received.filter { it.packageName == name }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(AnnotatedString(appLabel(name)), style = MaterialTheme.typography.bodyLarge)
          SettingsNote(
            listOfNotNull(
              "Its reminders ring here".takeIf { name in rung },
              "Uses your Cloudflare account".takeIf { name in cloud.apps },
              when {
                addresses.isEmpty() -> null
                addresses.any { it.address == null } -> "Notifications wait until Coco Cloud is set up and online"
                else -> "Gets notifications"
              },
            ).joinToString(". ") + ".",
          )
        }
        if (name in cloud.apps) TextButton({ app.cloudflare.takeBack(name) }) { Text("Remove") }
      }
    }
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

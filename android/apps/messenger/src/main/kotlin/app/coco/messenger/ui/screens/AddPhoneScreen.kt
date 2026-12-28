package app.coco.messenger.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudSync as OwnServer
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.IconLine
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.ui.ForSims
import app.coco.messenger.ui.SIM_ELSEWHERE
import app.coco.messenger.ui.SIM_HERE

private const val DOWNLOAD = "https://github.com/oxcl/cocoparrot/releases/download/messenger/coco-messenger.apk"

/** What to do on the other phone so that its SIM cards show here, and which ones do already. */
@Composable
fun AddPhoneScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val views by Cloud.sidebar.sidebar.collectAsStateWithLifecycle()
  val cloudflare = OwnServer.shared.state.collectAsStateWithLifecycle().value.access
  val lines = views?.allViews.orEmpty().filter { it.line != null }
  LaunchedEffect(Unit) { Cloud.screens.whileShown { Cloud.refreshViews(context) } }

  FormScaffold("Add a SIM card", onBack) {
    SettingsSection("On your other phone") {
      Step(1, "Install Coco Messenger", "Send yourself the link, and open it there.")
      PrimaryButton(
        { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, DOWNLOAD), null)) },
        Modifier.fillMaxWidth(), icon = Icons.Outlined.Share,
      ) { Text("Send the link") }
      if (cloudflare != null) {
        Step(2, "Turn on sync there", "It asks for it at the first start. Later it is in Settings, under Sync.")
        Step(3, "Sign in to the same Cloudflare account", "That is ${cloudflare.accountName}. It finds your server by itself.")
      } else {
        val account = CocoAuth.account
        Step(2, "Choose “I have a server already”", "It asks for it at the first start, under Turn on sync. Later it is in Settings, under Sync.")
        Step(3, "Sign in as ${account.user?.username.orEmpty()}", "Coco account server:\n${account.servers.authUrl}\nCoco Messenger server:\n${account.servers.serverUrl}")
      }
      SettingsNote("Its SIM cards then show up below and in the sidebar by themselves.")
    }
    SettingsSection("Your SIM cards") {
      lines.forEach { v ->
        val here = Cloud.isOwn(context, v.line!!.id)
        val (icon, says) = if (here) SIM_HERE else SIM_ELSEWHERE
        IconLine(icon, "${v.name}\n${if (here) "This phone" else v.line!!.deviceName}", description = says)
      }
      SettingsNote("One you put into this phone shows up by itself.")
      var apart by remember { mutableStateOf(ForSims.granted(context)) }
      val tellApart = rememberAccess(ForSims) {
        apart = true
        CloudSync.registerLines(context)
      }
      if (!apart) SecondaryButton(tellApart) { Text("Tell SIM cards apart") }
    }
  }
}

@Composable
private fun Step(number: Int, title: String, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
  Text("$number", Modifier.widthIn(min = 16.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
  Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

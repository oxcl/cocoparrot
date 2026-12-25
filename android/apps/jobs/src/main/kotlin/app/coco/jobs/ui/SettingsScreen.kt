package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.update.AboutSection
import app.coco.core.ui.IconTile
import app.coco.core.ui.ItemCard
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.Tones
import app.coco.jobs.BuildConfig
import app.coco.jobs.EditSetting
import app.coco.jobs.JobsApp
import app.coco.jobs.JobsBrand
import app.coco.jobs.OpenAccount
import app.coco.jobs.OpenWebsiteHook
import app.coco.jobs.data.Device
import app.coco.jobs.data.Registration
import app.coco.jobs.data.failure
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Website, words for agents, notifications, phones, the account and the app itself. */
@Composable
fun SettingsScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  val context = LocalContext.current
  val control = LocalData.current.control
  val settings by control.settings.collectAsStateWithLifecycle()
  val phones by control.phones.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) {
    coroutineScope {
      launch { control.refreshSettings() }
      launch { control.refreshPhones() }
    }
  }

  ListScreen("Settings", onBack, error) {
    settings?.let { now -> SETTING_FIELDS.forEach { field -> item { FieldCard(field, now.text(field.id)) { go(EditSetting(field.id)) } } } }
    item { ItemCard("Keep your website up to date", { go(OpenWebsiteHook) }, snippet = "Your website is sent your resumes whenever they change.") }
    item {
      Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        NotificationSettingsSection(NOTIFICATIONS_ABOUT)
        TestNotification()
      }
    }
    item { Part("Phones") { Phones(phones?.devices, Registration.deviceId(context)) } }
    item { CocoAccountRow(CocoAuth.account, onClick = { go(OpenAccount) }) }
    item { AboutSection(JobsBrand.appName, BuildConfig.VERSION_NAME) }
  }
}

/** What the notifications are for, on the first start and in Settings. */
const val NOTIFICATIONS_ABOUT = "You are told when there is something to write, a job is ready to submit, a follow-up is due, or an agent failed or went quiet."

/** Has the server notify every phone, to see that it arrives. */
@Composable
private fun TestNotification() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var said by remember { mutableStateOf<String?>(null) }
  SecondaryButton(onClick = {
    said = "Sending…"
    scope.launch {
      said = failure {
        Registration.register(context)
        val sent = JobsApp.of(context).api.testPush().devices
        said = when (sent) {
          0 -> "No phone wants notifications."
          1 -> "Sent to one phone. It should arrive in a moment."
          else -> "Sent to $sent phones. It should arrive in a moment."
        }
      }?.let { "Not sent: $it" } ?: said
    }
  }) { Text("Send a test notification") }
  said?.let { SettingsNote(it) }
}

@Composable
private fun Part(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.padding(top = 8.dp)) { SettingsSection(title, content) }

/** The phones that get notifications. [current] is the server's id of this one. */
@Composable
private fun ColumnScope.Phones(phones: List<Device>?, current: String?) {
  val control = LocalData.current.control
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  if (phones == null) SettingsNote("Not loaded yet.")
  if (phones?.isEmpty() == true) SettingsNote("No phone is registered yet.")
  phones?.forEach { phone ->
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      IconTile(Icons.Outlined.PhoneAndroid, tone = if (phone.id == current) null else Tones.Neutral)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(if (phone.id == current) "${phone.name} (this phone)" else phone.name, style = MaterialTheme.typography.titleSmall)
        SettingsNote("Last seen ${momentText(phone.lastSeenAt, use24Hour())}")
        SettingsNote(
          when (phone.transport) {
            "fcm" -> "Notified through Google"
            "socket" -> "Notified over its own connection"
            else -> "Gets no notifications"
          },
        )
        if (phone.id != current) SecondaryButton(danger = true, onClick = {
          scope.launch {
            val failed = failure { control.removePhone(phone.id) }
            undo.tell(failed?.let { "Not removed: $it" } ?: "${phone.name} removed", problem = failed != null)
          }
        }) { Text("Remove ${phone.name}") }
      }
    }
  }
  SettingsNote("Removing a phone also signs it out.")
}

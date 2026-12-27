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
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.SyncRow
import app.coco.core.onboarding.rememberAccess
import app.coco.core.push.CocoPush
import app.coco.core.ui.IconTile
import app.coco.core.ui.ItemCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.Tones
import app.coco.core.update.AboutSection
import app.coco.jobs.BuildConfig
import app.coco.jobs.EditSetting
import app.coco.jobs.JobsApp
import app.coco.jobs.JobsBrand
import app.coco.jobs.OpenAccount
import app.coco.jobs.OpenAgents
import app.coco.jobs.OpenHistory
import app.coco.jobs.OpenWebsiteHook
import app.coco.jobs.data.Device
import app.coco.jobs.data.Registration
import app.coco.jobs.data.failure
import app.coco.jobs.data.followUpsArePushed
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Website, words for agents (or, without one, what an assistant would do), phones, the account with everything about the server, and the app itself. */
@Composable
fun SettingsScreen(go: (NavKey) -> Unit, onBack: (() -> Unit)?) {
  val context = LocalContext.current
  val control = LocalServer.current.control
  val assisted = assisted()
  val push by CocoPush.choice.collectAsStateWithLifecycle()
  val settings by control.settings.collectAsStateWithLifecycle()
  val phones by control.phones.collectAsStateWithLifecycle()
  val me by control.me.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) {
    coroutineScope {
      launch { control.refreshSettings() }
      launch { control.refreshPhones() }
      launch { control.refreshMe() }
    }
  }

  ListScreen("Settings", onBack, error) {
    settings?.let { now -> SETTING_FIELDS.filter { assisted || it.id != GUIDE_TEXT }.forEach { field -> item { FieldCard(field, now.text(field.id)) { go(EditSetting(field.id)) } } } }
    settings?.takeIf { me?.ai == true }?.let { now -> item { Part("Coco") { CocoWorks(now.cocoWorks) } } }
    item { ItemCard("Keep your website up to date", { go(OpenWebsiteHook) }, snippet = "Your website is sent your resumes whenever they change.") }
    if (!assisted) {
      item { RemindersSection(followUpsArePushed(push)) }
      item { AssistantsEntry { go(OpenAgents) } }
      item { ItemCard("Activity", { go(OpenHistory) }, snippet = "Everything you did. Most of it can be undone.") }
    }
    item { Part("Phones") { Phones(phones?.devices, Registration.deviceId(context)); TestNotification() } }
    item { SyncRow(CocoAuth.account, "your jobs", onSetUp = { go(OpenAccount) }, onAccount = { go(OpenAccount) }) }
    item { AboutSection(JobsBrand.appName, BuildConfig.VERSION_NAME) }
  }
}

/** Coco judges, researches and writes by itself. */
@Composable
private fun CocoWorks(on: Boolean) {
  val server = LocalServer.current
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var wanted by remember(on) { mutableStateOf(on) }
  SwitchRow(
    "Coco does the work", wanted,
    { to ->
      wanted = to
      scope.launch {
        val failed = failure {
          server.control.saveSettings(buildJsonObject { put("cocoWorks", to) })
          server.today.refresh()
        }
        if (failed != null) wanted = on
        undo.tell(failed?.let { "Not changed: $it" } ?: if (to) "Coco starts within a minute" else "Coco stops after what it is at now", problem = failed != null)
      }
    },
    note = "It reads every job that is saved, finds out about the company, and writes your resume, letter and messages. It uses the AI you chose in Coco Hub.",
  )
}

/** Has the server notify every phone, to see that it arrives. */
@Composable
private fun TestNotification() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var said by remember { mutableStateOf<String?>(null) }
  SecondaryButton(rememberAccess(ForNotices) {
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
  val control = LocalServer.current.control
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
            "unified" -> "Notified through Coco Hub"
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

package app.coco.cloud.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.CloudApp
import app.coco.cloud.server.CloudServer
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/** The apps of the server, and what each is for, in the same words as on its own pages (workers/coco, web/apps.tsx). */
private val APPS = listOf(
  Triple("birthday", "Birthday", "Reminds you of birthdays, in time for a present"),
  Triple("calendar", "Calendar", "Your appointments, with birthdays and pills among them"),
  Triple("dialer", "Dialer", "Your calls and notes about them, on every phone"),
  Triple("jobs", "Jobs", "Finds jobs and keeps track of your applications"),
  Triple("mail", "Mail", "All your mail accounts in one place"),
  Triple("messenger", "Messenger", "Chats with your own agents and people"),
  Triple("pills", "Pills", "Your medicines, and when to take them"),
)

/** What is on on the server. */
@Composable
fun AppsScreen(server: CloudServer, onBack: () -> Unit) {
  val state by server.state.collectAsStateWithLifecycle()
  FormScaffold("Apps", onBack) {
    Text("Turn on what you use. An app that is off does nothing on your server, and what it has stays.", style = MaterialTheme.typography.bodyLarge)
    state.error?.let { SettingsNote(it, error = true) }
    val there = state.info?.apps ?: return@FormScaffold SettingsNote("Your server doesn't answer right now.")
    PaddedCard {
      APPS.forEach { (app, name, does) -> there[app]?.let { SwitchRow(name, it.on, { on -> server.turnApp(app, on) }, note = does) } }
    }
  }
}

/** Every app here that asked for something: to be received for, to be rung for. */
@Composable
fun AppsHere(app: CloudApp) {
  val received by app.apps.apps.collectAsStateWithLifecycle()
  val rung by app.reminders.apps.collectAsStateWithLifecycle()
  SettingsSection("Apps on this phone") {
    val names = (rung + received.map { it.packageName }).toSortedSet()
    if (names.isEmpty()) SettingsNote("None yet. A Coco app shows up here once it has a reminder or gets notifications.")
    names.forEach { name ->
      // An app can have several, one for each account in it.
      val addresses = received.filter { it.packageName == name }
      Column {
        Text(AnnotatedString(appLabel(name)), style = MaterialTheme.typography.bodyLarge)
        SettingsNote(
          listOfNotNull(
            "Its reminders ring here".takeIf { name in rung },
            when {
              addresses.isEmpty() -> null
              addresses.any { it.address == null } -> "Notifications wait until Coco Cloud is set up and online"
              else -> "Gets notifications"
            },
          ).joinToString(". ") + ".",
        )
      }
    }
  }
}

package app.coco.birthday.ui

import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.birthday.BirthdayBrand
import app.coco.birthday.BuildConfig
import app.coco.birthday.data.SettingsDto
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.PhoneAppState
import app.coco.core.network.CocoJson
import app.coco.core.ui.AboutSection
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.MenuField
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The Settings tab. [onAccount] opens the Coco account's page; [calendar] is how it stands with Coco Calendar on this phone. */
@Composable
fun SettingsScreen(calendar: PhoneAppState?, onAccount: () -> Unit) {
  SettingsScaffold(onBack = null, snackbarHost = { LocalMessages.current.Host() }) {
    CalendarCard(calendar)
    ReminderSettings()
    ContactSettings()
    CocoAccountRow(CocoAuth.account, onClick = onAccount)
    AboutSection(BirthdayBrand.appName, BuildConfig.VERSION_NAME)
  }
}

private val SettingsSaver = Saver<SettingsDto?, String>(
  save = { settings -> settings?.let { CocoJson.encodeToString(SettingsDto.serializer(), it) } },
  restore = { CocoJson.decodeFromString(SettingsDto.serializer(), it) },
)

/** As many as the server takes. */
private const val MAX_HOURS = 5
private val DAYS_AHEAD = listOf(0, 1, 2, 3, 5, 7, 10, 14, 21, 28)

/** When Coco Calendar reminds. Every change is saved on the server at once. */
@Composable
fun ReminderSettings() {
  val data = LocalData.current
  /** What the server has, and what is shown: the same, except while a change is on its way. */
  // Kept across tabs and pages: the section keeps its height, so Settings stays where it was scrolled to.
  var saved by rememberSaveable(stateSaver = SettingsSaver) { mutableStateOf<SettingsDto?>(null) }
  var shown by rememberSaveable(stateSaver = SettingsSaver) { mutableStateOf<SettingsDto?>(null) }
  var saving by remember { mutableStateOf<Job?>(null) }
  var error by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) {
    runCatching { data.api.settings() }
      .onSuccess { saved = it; shown = it }
      .onFailure { error = data.reason(it) }
  }

  /** Changes go out one after the other, so the last one made is the one that stays. */
  fun change(next: SettingsDto) {
    shown = next
    error = null
    val before = saving
    // The app's scope: switching tabs doesn't lose the change.
    saving = data.scope.launch {
      before?.join()
      runCatching { data.api.saveSettings(next) }
        .onSuccess { saved = it }
        .onFailure { error = "Not saved. ${data.reason(it)}"; if (shown == next) shown = saved }
    }
  }

  SettingsSection("Reminders") {
    shown?.let { s ->
      SettingsNote("Coco Calendar reminds you: of everyone on the day, of starred people some days ahead too.")
      Text("Remind me at", style = MaterialTheme.typography.labelLarge)
      Hours(s.notifyHours) { change(s.copy(notifyHours = it)) }
      SettingsNote("Up to $MAX_HOURS hours. At each one you are reminded again.")
      MenuField((DAYS_AHEAD + s.daysBefore).distinct().sorted(), s.daysBefore, { change(s.copy(daysBefore = it)) }, ::daysAheadText, label = "Starred people")
      SettingsNote("And on the day, like everyone.")
      SettingsNote("Time zone: ${s.timeZone} (this phone's)")
    }
    if (shown == null && error == null) SettingsNote("Loading…")
    error?.let { SettingsNote(it, error = true) }
  }
}

/** Every hour of the day, the ones to be reminded at chosen. The last one stays. */
@Composable
private fun Hours(hours: List<Int>, onChange: (List<Int>) -> Unit) = ChipRow {
  (0..23).forEach { h ->
    val on = h in hours
    ChoiceChip(
      hourText(h), on, { if (!on) onChange((hours + h).sorted()) else if (hours.size > 1) onChange(hours - h) },
      Modifier.widthIn(min = 70.dp), enabled = on || hours.size < MAX_HOURS, many = true,
    )
  }
}

@Composable
private fun ContactSettings() {
  val contacts = rememberContactImport()
  SettingsSection("Contacts") {
    SettingsNote("Adds the birthdays and anniversaries saved in this phone's contacts. People already added are left as they are.")
    SecondaryButton(contacts.start, enabled = !contacts.running) { Text(if (contacts.running) "Importing…" else "Import from contacts") }
  }
}

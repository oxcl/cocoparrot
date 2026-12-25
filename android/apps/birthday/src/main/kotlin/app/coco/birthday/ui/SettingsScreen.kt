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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.cloud.SyncRow
import app.coco.core.handover.CalendarBanner
import app.coco.core.auth.CocoAuth
import app.coco.core.network.CocoJson
import app.coco.core.update.AboutSection
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.MenuField
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The Settings tab. [onAccount] opens the Coco account's page, [onSync] the way to one. */
@Composable
fun SettingsScreen(onAccount: () -> Unit, onSync: () -> Unit) {
  SettingsScaffold(onBack = null, snackbarHost = { LocalMessages.current.Host() }) {
    CalendarBanner(download = BuildConfig.CALENDAR_DOWNLOAD)
    ReminderSettings()
    ContactSettings()
    SyncRow(CocoAuth.account, "your birthdays", onSetUp = onSync, onAccount = onAccount)
    AboutSection(BirthdayBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** As many as the server takes. */
private const val MAX_HOURS = 5
private val DAYS_AHEAD = listOf(0, 1, 2, 3, 5, 7, 10, 14, 21, 28)

/** When Coco Calendar reminds. */
@Composable
fun ReminderSettings() {
  val birthdays = LocalData.current.birthdays
  val times by birthdays.times.collectAsStateWithLifecycle()
  SettingsSection("Reminders") {
    SettingsNote("Coco Calendar reminds you: of everyone on the day, of starred people some days ahead too.")
    Text("Remind me at", style = MaterialTheme.typography.labelLarge)
    Hours(times.notifyHours) { birthdays.setTimes(times.copy(notifyHours = it)) }
    SettingsNote("Up to $MAX_HOURS hours. At each one you are reminded again.")
    MenuField((DAYS_AHEAD + times.daysBefore).distinct().sorted(), times.daysBefore, { birthdays.setTimes(times.copy(daysBefore = it)) }, ::daysAheadText, label = "Starred people")
    SettingsNote("And on the day, like everyone.")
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

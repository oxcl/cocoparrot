package app.coco.calendar.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.BuildConfig
import app.coco.calendar.CalendarBrand
import app.coco.calendar.core.CalendarKind
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.WeekStart
import app.coco.calendar.core.calendarNameProblem
import app.coco.calendar.data.TestPushResult
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.SyncRow
import app.coco.core.handover.HubReminders
import app.coco.core.handover.HubSettings
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormDialog
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.update.AboutSection
import kotlinx.coroutines.launch

private val FIRST_GROUPS = listOf("Mine", "Birthdays", "Pills")

@Composable
fun SettingsScreen(onBack: () -> Unit, onAccount: () -> Unit, onSetUp: () -> Unit, onCalendar: (String) -> Unit) {
  val agenda = rememberAgenda()
  val repo = rememberRepo()
  val context = LocalContext.current
  val app = app(context)
  val scope = rememberCoroutineScope()
  var note by remember { mutableStateOf<String?>(null) }
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val signedIn = account is AccountState.SignedIn
  var adding by rememberSaveable { mutableStateOf(false) }
  val snapshot = agenda?.snapshot
  val state by repo.state.collectAsStateWithLifecycle()
  val calendars = state.calendars

  SettingsScaffold(onBack) {
    SettingsSection("Calendars") {
      val groups = calendars.groupBy {
        when (it.kind) {
          CalendarKind.OWN -> "Mine"
          CalendarKind.BIRTHDAYS -> "Birthdays"
          CalendarKind.PILLS -> "Pills"
          CalendarKind.EXTERNAL -> it.accountEmail ?: "Other accounts"
        }
      }
      for (title in FIRST_GROUPS + (groups.keys - FIRST_GROUPS)) {
        val group = groups[title] ?: continue
        Text(title, style = MaterialTheme.typography.titleSmall)
        for (calendar in group) {
          CalendarRow(calendar, onOpen = { onCalendar(calendar.id) }) { visible ->
            scope.launch { repo.changeCalendar(calendar.id) { it.copy(visible = visible) } }
          }
        }
      }
      ChipRow {
        SecondaryButton(onClick = { adding = true }) { Text("Add a calendar") }
        val others = rememberFeature(OtherCalendars, onSetUp) {
          note = "Reading your other calendars…"
          scope.launch { note = app.refresh() ?: "Up to date" }
        }
        SecondaryButton(onClick = others) { Text(if (signedIn) "Refresh now" else "Google and Outlook") }
      }
      note?.let { SettingsNote(it) }
      if (signedIn) SettingsNote("Google and Outlook calendars come from the accounts connected in Coco Mail.")
    }
    SettingsSection("Week starts on") {
      val starts = listOf(WeekStart.SATURDAY, WeekStart.SUNDAY, WeekStart.MONDAY)
      ChipChoice(null, starts.map { it.name to weekdayName(it.day) }, snapshot?.settings?.weekStart?.name) { chosen ->
        scope.launch { repo.setWeekStart(WeekStart.valueOf(chosen)) }
      }
    }
    SettingsSection("Reminders") { HubSettings("Coco Hub rings your alerts and reminders. It has the test alarm and what your phone must allow.") }
    SyncRow(CocoAuth.account, "your events", onSetUp = onAccount, onAccount = onAccount)
    if (signedIn) SettingsSection("Sync") { SyncState() }
    AboutSection(CalendarBrand.appName, BuildConfig.VERSION_NAME)
  }
  if (adding) NewCalendarDialog(onDismiss = { adding = false }) { name, color ->
    adding = false
    scope.launch { repo.createCalendar(name, color) }
  }
}

private fun weekdayName(monday0: Int) = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")[monday0]

@Composable
private fun CalendarRow(calendar: EventCalendar, onOpen: () -> Unit, onVisible: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    ColorDot(calendar.color, 18)
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
      Text(calendar.name, style = MaterialTheme.typography.bodyLarge)
      if (calendar.isDefault) SettingsNote("New events go here")
      calendar.error?.let { SettingsNote(it, error = true) }
    }
    Switch(calendar.visible, onVisible, Modifier.semantics { contentDescription = "Show ${calendar.name}" })
  }
}

/** What a test notification came to; the phones that aren't connected get it when they are. */
private fun testText(r: TestPushResult): String {
  fun phones(n: Int) = if (n == 1) "1 phone" else "$n phones"
  return when {
    r.devices == 0 -> "The server doesn't know how to reach this phone yet."
    r.delivered == 0 && r.waiting == 0 -> "The server couldn't reach ${phones(r.devices)}."
    else -> listOfNotNull(
      "Sent to ${r.delivered} of ${phones(r.devices)}. It should arrive in a moment.".takeIf { r.delivered > 0 },
      "${phones(r.waiting)} not connected now: it arrives when the connection is back.".takeIf { r.waiting > 0 },
    ).joinToString(" ")
  }
}

@Composable
private fun SyncState() {
  val context = LocalContext.current
  val app = app(context)
  val repo = rememberRepo()
  val scope = rememberCoroutineScope()
  var note by remember { mutableStateOf<String?>(null) }
  val state by repo.state.collectAsStateWithLifecycle()
  val waiting by androidx.compose.runtime.produceState<Boolean?>(null, state, note) { value = repo.hasUnsent() }
  waiting?.let { SettingsNote(if (it) "Some changes are waiting to be sent to the server." else "All changes are on the server.") }
  SecondaryButton(onClick = {
    note = "Syncing…"
    scope.launch {
      note = runCatching { app.sync.sync(); HubReminders.publish(); "Synced" }.getOrElse { it.message ?: "Couldn't reach the server" }
    }
  }) { Text("Sync now") }
  note?.let { SettingsNote(it) }
  var test by remember { mutableStateOf<String?>(null) }
  SecondaryButton(onClick = {
    test = "Sending…"
    scope.launch {
      test = runCatching {
        app.registration.register()
        testText(app.api.testPush())
      }.getOrElse { it.message ?: "Couldn't reach the server" }
    }
  }) { Text("Send a test notification") }
  test?.let { SettingsNote(it) }
}

@Composable
private fun NewCalendarDialog(onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
  var name by rememberSaveable { mutableStateOf("") }
  var color by rememberSaveable { mutableStateOf(PALETTE[5].first) }
  FormDialog("New calendar", "Add", onConfirm = { onCreate(name, color) }, onDismiss = onDismiss, enabled = calendarNameProblem(name) == null) {
    // Nothing is said about a name that is still to be typed.
    val problem = calendarNameProblem(name).takeIf { name.isNotBlank() }
    CocoTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, isError = problem != null, supportingText = problem?.let { { Text(it) } })
    ColorPicker(color, { color = it ?: color })
  }
}

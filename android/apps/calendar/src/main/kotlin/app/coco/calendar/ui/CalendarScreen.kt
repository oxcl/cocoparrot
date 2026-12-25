package app.coco.calendar.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.core.CalendarKind
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.calendarNameProblem
import app.coco.calendar.data.Saved
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow
import kotlinx.coroutines.launch

/** One calendar: name, colour and default alerts. Saved as they are changed. */
@Composable
fun CalendarScreen(id: String, onBack: () -> Unit) {
  val repo = rememberRepo()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by repo.state.collectAsStateWithLifecycle()
  val calendar = state.calendar(id)
  var deleting by rememberSaveable { mutableStateOf(false) }

  fun change(to: (EventCalendar) -> EventCalendar) {
    scope.launch { (repo.changeCalendar(id, to) as? Saved.Refused)?.let { context.say(it.reason) } }
  }

  SettingsScaffold(onBack = onBack, title = "Calendar") {
    val c = calendar ?: return@SettingsScaffold
    // Typed text is shown as typed; it is saved whenever it is a name.
    var name by rememberSaveable(id) { mutableStateOf(c.name) }
    CocoTextField(
      name,
      { typed ->
        name = typed
        if (calendarNameProblem(typed) == null) change { it.copy(name = typed) }
      },
      label = { Text("Name") }, singleLine = true, isError = calendarNameProblem(name) != null,
      supportingText = calendarNameProblem(name)?.let { problem -> { Text(problem) } }, modifier = Modifier.fillMaxWidth(),
    )
    c.accountEmail?.let { SettingsNote("From $it") }
    c.error?.let { SettingsNote(it, error = true) }
    // Coco Birthday and Coco Pills decide when these ring, also while they are hidden.
    val note = when (c.kind) {
      CalendarKind.BIRTHDAYS -> "You are reminded of them either way. When is set in Coco Birthday, or for one date on its own page here."
      CalendarKind.PILLS -> "How your pills ring is set in Coco Pills. Hiding them here doesn't stop them ringing."
      else -> null
    }
    SwitchRow(if (note != null) "Show it" else "Show it, and ring its alerts", c.visible, { on -> change { it.copy(visible = on) } })
    note?.let { SettingsNote(it) }
    SettingsSection("Colour") { ColorPicker(c.color, { hex -> if (hex != null) change { it.copy(color = hex) } }) }
    if (note == null) {
      SettingsSection("Alerts of events") { AlertsEditor(c.alerts, false, { list -> change { it.copy(alerts = list.orEmpty()) } }) }
      SettingsSection("Alerts of all-day events") { AlertsEditor(c.allDayAlerts, true, { list -> change { it.copy(allDayAlerts = list.orEmpty()) } }) }
    }
    if (c.isOwn) {
      if (c.isDefault) {
        SettingsNote("New events go to this calendar.")
      } else {
        SecondaryButton(onClick = { scope.launch { repo.setDefaultCalendar(id) } }) { Text("Put new events here") }
        SecondaryButton(onClick = { deleting = true }, danger = true) { Text("Delete this calendar") }
      }
    }
  }
  if (deleting) {
    ConfirmDelete(
      "Delete this calendar?", "Its events are deleted too, on every device.", onDismiss = { deleting = false },
      onConfirm = {
        scope.launch {
          when (val result = repo.deleteCalendar(id)) {
            is Saved.Done -> onBack()
            is Saved.Refused -> context.say(result.reason)
          }
        }
      },
    )
  }
}

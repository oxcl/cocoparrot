package app.coco.calendar.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.Alert
import app.coco.calendar.core.AlertText
import app.coco.core.alarm.AlarmNumberFields
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.AlarmStylePicker
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormDialog
import app.coco.core.ui.TimeField

/**
 * The alerts of an event or a calendar. With [inherited] (the calendar's, for an event) null [alerts] means "use those",
 * and that is one of the choices.
 */
@Composable
fun AlertsEditor(alerts: List<Alert>?, allDay: Boolean, onChange: (List<Alert>?) -> Unit, inherited: List<Alert>? = null) {
  // Which row is being changed; the size of the list for a new one.
  var editing by remember { mutableStateOf<Int?>(null) }
  val askForReminder = rememberAccess(ForReminders)
  val alarms = rememberAccess(ForAlarms)
  val askForAlarm = rememberAccess(ForReminders, onGranted = alarms)
  val use24 = use24Hour()
  Column(Modifier.fillMaxWidth(), verticalArrangement = spaced) {
    if (inherited != null) {
      ChoiceCard(
        "Use the calendar's alerts",
        if (inherited.isEmpty()) "The calendar has none." else inherited.joinToString("\n") { AlertText.of(it, allDay, use24) },
        selected = alerts == null, onClick = { onChange(null) },
      )
      ChoiceCard("Alerts of its own", "Only for this event.", selected = alerts != null, onClick = { if (alerts == null) onChange(inherited) })
    }
    val list = alerts ?: if (inherited == null) emptyList() else return@Column
    list.forEachIndexed { i, alert ->
      CocoCard(onClick = { editing = i }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(AlertText.whenText(alert.before, allDay, use24), style = MaterialTheme.typography.bodyLarge)
            Text(AlertText.style(alert.style), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          IconButton(onClick = { onChange(list.filterIndexed { n, _ -> n != i }) }) { Icon(Icons.Outlined.Close, "Remove the alert ${AlertText.whenText(alert.before, allDay, use24)}") }
        }
      }
    }
    if (list.isEmpty()) Text("No alerts", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (list.size < Alert.MAX_PER_EVENT) {
      TextButton(onClick = { editing = list.size }) {
        Icon(Icons.Outlined.Add, null)
        Text("Add an alert", Modifier.padding(start = 8.dp))
      }
    }
  }
  editing?.let { i ->
    val list = alerts.orEmpty()
    AlertDialogFor(list.getOrNull(i) ?: Alert(before = if (allDay) -9 * 60 else 10), allDay, onDismiss = { editing = null }) { new ->
      editing = null
      onChange((if (i < list.size) list.mapIndexed { n, a -> if (n == i) new else a } else list + new).sortedByDescending { it.before })
      // It is kept whatever they answer: a phone that doesn't allow it yet can later.
      if (new.style == AlarmStyle.ALARM) askForAlarm() else askForReminder()
    }
  }
}

private val TIMED = listOf(0, 5, 10, 15, 30, 60, 120, 1440, 10080)
private val DAYS = listOf(0, 1, 2, 7)
private val UNITS = listOf("minutes" to 1, "hours" to 60, "days" to 1440, "weeks" to 10080)

@Composable
private fun AlertDialogFor(initial: Alert, allDay: Boolean, onDismiss: () -> Unit, onSave: (Alert) -> Unit) {
  var alert by remember { mutableStateOf(initial) }
  var custom by remember { mutableStateOf(if (allDay) AlertText.daysBefore(initial.before) !in DAYS else initial.before !in TIMED) }
  val use24 = use24Hour()
  FormDialog("Alert", "OK", onConfirm = { onSave(alert) }, onDismiss = onDismiss) {
        if (allDay) {
          val days = AlertText.daysBefore(alert.before)
          val minute = Math.floorMod(AlertText.timeOfDayOf(alert.before), 1440)
          ChipRow {
            for (d in DAYS) {
              val label = when (d) {
                0 -> "Same day"
                7 -> "1 week before"
                else -> "$d day${if (d == 1) "" else "s"} before"
              }
              ChoiceChip(label, !custom && d == days, { custom = false; alert = alert.copy(before = AlertText.allDayBefore(d, minute)) })
            }
            ChoiceChip("Custom", custom, { custom = true })
          }
          if (custom) NumberInput("Days before", days, 0..28) { alert = alert.copy(before = AlertText.allDayBefore(it, minute)) }
          TimeField(minute, { alert = alert.copy(before = AlertText.allDayBefore(AlertText.daysBefore(alert.before), it)) }, use24, Modifier.fillMaxWidth(), "At")
        } else {
          ChipRow {
            for (m in TIMED) ChoiceChip(AlertText.whenText(m, false, use24), !custom && m == alert.before, { custom = false; alert = alert.copy(before = m) })
            ChoiceChip("Custom", custom, { custom = true })
          }
          if (custom) {
            var unit by remember { mutableIntStateOf(UNITS.lastOrNull { alert.before != 0 && alert.before % it.second == 0 }?.second ?: 1) }
            NumberInput("Before", alert.before / unit, 0..Alert.BEFORE.last / unit) { alert = alert.copy(before = it * unit) }
            ChipRow {
              for ((name, size) in UNITS) ChoiceChip(name, unit == size, {
                val n = alert.before / unit
                unit = size
                alert = alert.copy(before = (n * size).coerceAtMost(Alert.BEFORE.last))
              })
            }
          }
        }
        Text("How", style = MaterialTheme.typography.titleSmall)
        AlarmStylePicker(alert.rule) { alert = alert.copy(style = it.style) }
        AlarmNumberFields(alert.rule) { alert = alert.copy(snoozeMin = it.snoozeMin, nagEveryMin = it.nagEveryMin, nagMax = it.nagMax) }
  }
}

/** A whole number in [range], counted as soon as what is typed is one. */
@Composable
fun NumberInput(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
  var text by remember(value) { mutableStateOf(value.toString()) }
  CocoTextField(
    text,
    { typed ->
      text = typed.filter(Char::isDigit).take(5)
      text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
    },
    label = { Text(label) }, singleLine = true, modifier = Modifier.width(160.dp),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
  )
}

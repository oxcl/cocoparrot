package app.coco.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A time of day as minutes after midnight, in words: "15:00", or "3:00 PM". */
fun timeOfDay(minutes: Int, use24Hour: Boolean): String {
  val h = minutes / 60
  val m = (minutes % 60).toString().padStart(2, '0')
  return if (use24Hour) "${h.toString().padStart(2, '0')}:$m" else "${(h + 11) % 12 + 1}:$m ${if (h < 12) "AM" else "PM"}"
}

/** One tappable card showing a time of day that opens a clock; the companion of [CalendarDateField]. [minutes] is after midnight. */
@Composable
fun TimeField(minutes: Int, onChange: (Int) -> Unit, use24Hour: Boolean, modifier: Modifier = Modifier, label: String = "Time") {
  var open by remember { mutableStateOf(false) }
  CocoCard(modifier, onClick = { open = true }) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
      Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(timeOfDay(minutes, use24Hour), style = MaterialTheme.typography.bodyLarge)
    }
  }
  if (open) TimePickerDialog(minutes, use24Hour, label, onDismiss = { open = false }) { open = false; onChange(it) }
}

/** A clock to pick a time of day on, in minutes after midnight. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerDialog(minutes: Int, use24Hour: Boolean, title: String = "Time", onDismiss: () -> Unit, onPick: (Int) -> Unit) {
  val state = rememberTimePickerState(minutes / 60, minutes % 60, use24Hour)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimePicker(state) } },
    confirmButton = { TextButton(onClick = { onPick(state.hour * 60 + state.minute) }) { Text("OK") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

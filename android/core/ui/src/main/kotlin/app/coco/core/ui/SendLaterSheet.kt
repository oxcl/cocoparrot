package app.coco.core.ui

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** The times offered for a message written at [now], the soonest first. */
internal fun laterTimes(now: ZonedDateTime): List<Pair<String, ZonedDateTime>> {
  val today = now.toLocalDate()
  fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(now.zone)
  val tomorrow = today.plusDays(1)
  val monday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
  return listOfNotNull(
    ("This afternoon" to at(today, 13)).takeIf { now.hour in 5..<12 },
    ("This evening" to at(today, 18)).takeIf { now.hour in 5..<17 },
    // Past midnight "tomorrow" is the day that begins.
    if (now.hour < 5) "This morning" to at(today, 8) else "Tomorrow morning" to at(tomorrow, 8),
    ("Tomorrow afternoon" to at(tomorrow, 13)).takeIf { now.hour >= 5 },
    ("Monday morning" to at(monday, 8)).takeIf { monday != tomorrow },
  )
}

/** When a message is to be sent: a few likely times, or any other. [note] stands under them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendLaterSheet(onPick: (Long) -> Unit, onDismiss: () -> Unit, title: String = "Send later", note: (@Composable () -> Unit)? = null) {
  val context = LocalContext.current
  val use24 = DateFormat.is24HourFormat(context)
  val now = remember { ZonedDateTime.now() }
  var day by remember { mutableStateOf<LocalDate?>(null) }
  var choosing by remember { mutableStateOf(false) }
  var past by remember { mutableStateOf(false) }

  if (choosing) {
    val start = now.plusHours(1)
    return when (val d = day) {
      null -> CalendarPickerDialog(
        initial = PickedDate(Calendar.Gregorian, start.monthValue, start.dayOfMonth, start.year), allowNoYear = false, title = "Which day?",
        onDismiss = { choosing = false },
        onPick = { p -> day = Cal.toDayNumber(p.calendar, CalDate(p.year!!, p.month, p.day)).let(LocalDate::ofEpochDay) },
      )
      else -> TimePickerDialog(start.hour * 60, use24, "What time?", onDismiss = { choosing = false; day = null }) { minutes ->
        val at = d.atStartOfDay().plusMinutes(minutes.toLong()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        choosing = false
        day = null
        if (at > System.currentTimeMillis()) onPick(at) else past = true
      }
    }
  }
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
      Text(title, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
      if (past) SettingsNote("That time has passed. Choose a later one.", error = true, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
      laterTimes(now).forEach { (name, at) -> SheetRow(Icons.Outlined.Schedule, name, timeOfDay(at.hour * 60 + at.minute, use24)) { onPick(at.toInstant().toEpochMilli()) } }
      SheetRow(Icons.Outlined.DateRange, "Pick a date and time") { past = false; choosing = true }
      note?.invoke()
    }
  }
}

/** One thing to choose in a sheet from the bottom, with [end] at the end of its line. */
@Composable
fun SheetRow(icon: ImageVector, text: String, end: String? = null, danger: Boolean = false, onClick: () -> Unit) {
  val scheme = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = if (danger) scheme.error else scheme.onSurfaceVariant)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (danger) scheme.error else scheme.onSurface)
    if (end != null) Text(end, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
  }
}

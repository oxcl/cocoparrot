package app.coco.calendar.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.Event
import app.coco.calendar.data.ParsedIcs
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Occurrences
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.MenuField
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsScaffold
import kotlinx.coroutines.launch

/** What is in an .ics file, and where to put it. Nothing is stored until Add is tapped. */
@Composable
fun ImportScreen(ics: String, onClose: () -> Unit) {
  val agenda = rememberAgenda()
  val context = LocalContext.current
  val app = app(context)
  val scope = rememberCoroutineScope()
  var parsed by remember { mutableStateOf<ParsedIcs?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var attempt by remember { mutableStateOf(0) }
  var chosen by rememberSaveable { mutableStateOf<String?>(null) }
  var adding by remember { mutableStateOf(false) }
  LaunchedEffect(ics, attempt) {
    problem = null
    runCatching { app.api.parseIcs(ics) }.onSuccess { parsed = it }.onFailure { problem = it.message ?: "Couldn't reach the server" }
  }
  val own = agenda?.snapshot?.calendars?.filter { it.isOwn }.orEmpty()
  val calendar = own.firstOrNull { it.id == chosen } ?: agenda?.snapshot?.defaultCalendar

  SettingsScaffold(onBack = onClose, title = "Import") {
    val file = parsed
    if (file == null) {
      val failed = problem
      if (failed == null) {
        CenteredProgress(Modifier.padding(32.dp))
      } else {
        Text(failed, color = MaterialTheme.colorScheme.error)
        PrimaryButton(onClick = { attempt++ }) { Text("Try again") }
      }
      return@SettingsScaffold
    }
    // A cancellation takes events away (the server does it by their UIDs, wherever they are).
    val cancels = file.method == "CANCEL"
    if (file.events.isEmpty()) Text("There is no event in this file")
    else if (cancels) Text(if (file.events.size == 1) "This file cancels this event:" else "This file cancels these events:", style = MaterialTheme.typography.titleMedium)
    for (event in file.events.take(50)) {
      PaddedCard {
        Text(event.title.ifBlank { "(No title)" }, style = MaterialTheme.typography.titleMedium)
        Text(whenText(event, agenda?.zone ?: java.time.ZoneId.systemDefault().id, use24Hour()))
        event.rrule?.let { Text(repeatText(it, event.start, event.timeZone.takeUnless { event.allDay })) }
        if (event.location.isNotBlank()) Text(event.location, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    if (file.events.size > 50) Text("And ${file.events.size - 50} more events")
    file.notes.forEach { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (file.events.isEmpty()) return@SettingsScaffold
    if (!cancels) MenuField(own, calendar, { chosen = it.id }, { it.name }, label = "Put into", placeholder = "Choose a calendar")
    PrimaryButton(enabled = !adding, onClick = {
      adding = true
      scope.launch {
        runCatching {
          val result = app.api.importIcs(ics, calendar?.id.takeUnless { cancels })
          app.sync.sync()
          result
        }.onSuccess {
          context.say("Added ${it.created}, updated ${it.updated}, removed ${it.removed}")
          onClose()
        }.onFailure { context.say("Couldn't ${if (cancels) "remove" else "add"}: ${it.message ?: "no connection"}") }
        adding = false
      }
    }) { Text(if (cancels) removeLabel(file.events.size) else "Add") }
    SecondaryButton(onClick = onClose) { Text("Cancel") }
  }
}

internal fun removeLabel(events: Int) = if (events == 1) "Remove it" else "Remove them"

/** "Wednesday 23 December 2026 · 2 Dey 1405, 15:00–16:00", on this phone's clock. */
private fun whenText(e: Event, zone: String, use24Hour: Boolean): String {
  val (startAt, endAt) = runCatching { Occurrences.times(e.time, zone) }.getOrElse { return e.start }
  val first = dayOf(startAt, zone)
  val last = if (endAt > startAt) dayOf(endAt - 1, zone) else first
  fun date(day: Long) = "${weekdayName(day)} ${Cal.format(Calendar.Gregorian, gregorian(day))} · ${Cal.format(Calendar.Jalali, shamsi(day))}"
  fun clock(at: Long) = app.coco.calendar.core.EventText.clock(at, zone, use24Hour)
  return when {
    e.allDay && first == last -> date(first)
    e.allDay -> "${date(first)}\nto ${date(last)}"
    first == last -> "${date(first)}\n${clock(startAt)}–${clock(endAt)}"
    else -> "${date(first)} ${clock(startAt)}\nto ${date(app.coco.calendar.core.EventText.endDay(startAt, endAt, false, zone))} ${clock(endAt)}"
  }
}

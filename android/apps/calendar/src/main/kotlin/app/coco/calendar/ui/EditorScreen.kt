package app.coco.calendar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.Draft
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventKind
import app.coco.calendar.core.EventMark
import app.coco.calendar.core.Mark
import app.coco.calendar.core.MarkIcon
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.Scope
import app.coco.calendar.data.Saved
import app.coco.core.calendar.Zones
import app.coco.core.network.CocoJson
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CalendarDateField
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.FormDialog
import app.coco.core.ui.MenuField
import app.coco.core.ui.PickerField
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.TimeField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Colours an event or calendar can have. */
val PALETTE = listOf(
  "#d93025" to "Red", "#f4511e" to "Orange", "#f6bf26" to "Yellow", "#0b8043" to "Green", "#039be5" to "Light blue",
  "#3f51b5" to "Blue", "#8e24aa" to "Purple", "#e67c73" to "Pink", "#795548" to "Brown", "#616161" to "Grey",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPicker(selected: String?, onPick: (String?) -> Unit, inherited: String? = null) {
  FlowRow(horizontalArrangement = spaced, verticalArrangement = spaced) {
    val choices = listOfNotNull(inherited?.let { null to "Calendar colour" }) + PALETTE
    for ((hex, name) in choices) {
      val on = hex.equals(selected, ignoreCase = true)
      Box(
        Modifier.size(44.dp).clip(CircleShape).clickable { onPick(hex) }
          .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Transparent, CircleShape)
          .padding(5.dp).clip(CircleShape).background(colorOf(hex ?: inherited!!)).semantics { contentDescription = name; this.selected = on },
        contentAlignment = Alignment.Center,
      ) {
        if (on) Icon(Icons.Default.Check, null, tint = androidx.compose.ui.graphics.Color.White)
        else if (hex == null) Text("A", color = androidx.compose.ui.graphics.Color.White)
      }
    }
  }
}

/** What the editor opens with: a new event, an occurrence to change, or a copy of one with what the month shows of it. */
private class Opened(val draft: Event, val target: Occurrence?, val mark: EventMark? = null)

@Composable
fun EditorScreen(id: String?, at: String?, day: Long, minute: Int?, copy: Boolean, onClose: () -> Unit, onSaved: () -> Unit) {
  val agenda = rememberAgenda()
  val repo = rememberRepo()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  // What the editor started from is kept through rotation and a look elsewhere, whatever a sync brings meanwhile.
  var first by rememberSaveable { mutableStateOf<String?>(null) }
  var text by rememberSaveable { mutableStateOf<String?>(null) }
  var firstMark by rememberSaveable { mutableStateOf<String?>(null) }
  // What was chosen for the month, for a new event only: an old one has it on its page.
  var mark by rememberSaveable { mutableStateOf<String?>(null) }
  var target by remember { mutableStateOf<Occurrence?>(null) }
  LaunchedEffect(agenda) {
    val a = agenda ?: return@LaunchedEffect
    // Once: what a save or a sync changes afterwards is not looked up again.
    if (target != null) return@LaunchedEffect
    val opened = withContext(Dispatchers.Default) {
      if (id == null) {
        val from = minute ?: defaultMinute(day, a.zone)
        Opened(Draft.new(a.snapshot, day, from, a.zone), null)
      } else {
        val o = a.find(id, at, System.currentTimeMillis()) ?: return@withContext null
        val calendar = a.snapshot.defaultCalendar?.id.orEmpty()
        if (copy) Opened(Draft.copy(o, calendar), null, a.snapshot.markToCopy(o.event)) else Opened(Draft.of(o), o)
      }
    } ?: return@LaunchedEffect onClose()
    target = opened.target
    if (first == null) {
      val json = CocoJson.encodeToString(Event.serializer(), opened.draft)
      first = json
      text = json
      mark = opened.mark?.let { CocoJson.encodeToString(EventMark.serializer(), it) }
      firstMark = mark
    }
  }
  val draft = remember(text) { text?.let { CocoJson.decodeFromString(Event.serializer(), it) } }
  val original = remember(first) { first?.let { CocoJson.decodeFromString(Event.serializer(), it) } }
  val chosen = remember(mark) { mark?.let { CocoJson.decodeFromString(EventMark.serializer(), it) } }
  val changed = text != first || mark != firstMark

  var leaving by rememberSaveable { mutableStateOf(false) }
  var asking by rememberSaveable { mutableStateOf(false) }
  var saving by remember { mutableStateOf(false) }
  val leave = { if (changed) leaving = true else onClose() }
  BackHandler(onBack = leave)

  fun change(new: Event) {
    text = CocoJson.encodeToString(Event.serializer(), new)
  }

  val series = target?.series
  fun save(scopeChosen: Scope) {
    val e = draft ?: return
    saving = true
    scope.launch {
      val o = target
      val result = if (o == null) repo.createEvent(e, chosen) else repo.updateEvent(o.eventId, e, scopeChosen, o.start, original)
      saving = false
      when (result) {
        is Saved.Done -> onSaved()
        is Saved.Refused -> context.say(result.reason)
      }
    }
  }

  Scaffold(
    topBar = {
      CocoTopBar((if (id == null || copy) "New " else "Edit ") + if (draft?.isReminder == true) "reminder" else "event", navigation = { IconButton(onClick = leave) { Icon(Icons.Outlined.Close, "Close") } })
    },
  ) { padding ->
    val e = draft ?: return@Scaffold
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
      Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Which of the two it is, is chosen when it is made.
        if (id == null) ChipChoice(null, listOf(EventKind.EVENT.name to "Event", EventKind.REMINDER.name to "Reminder"), e.kind.name) { change(Draft.withKind(e, EventKind.valueOf(it))) }
        CocoTextField(
          e.title, { change(e.copy(title = it)) }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth(),
          textStyle = MaterialTheme.typography.titleLarge, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        EditorTimes(e, agenda?.zone.orEmpty(), ::change)

        var repeating by remember { mutableStateOf(false) }
        val ruleStart = ruleStart(e, original ?: e, target)
        val ruleZone = (target?.replaced() ?: e).let { of -> of.timeZone.takeUnless { of.allDay } }
        PickerField(repeatText(e.rrule, ruleStart, ruleZone), { repeating = true }, label = "Repeats")
        if (repeating) {
          RepeatDialog(e.rrule, ruleStart, ruleZone, onDismiss = { repeating = false }) {
            repeating = false
            change(e.copy(rrule = it))
          }
        }

        val own = agenda?.snapshot?.calendars?.filter { it.isOwn }.orEmpty()
        val calendar = own.firstOrNull { it.id == e.calendarId }
        MenuField(own, calendar, { change(e.copy(calendarId = it.id)) }, { it.name }, label = "Calendar", placeholder = "Choose a calendar")

        if (id == null || copy) {
          val shown = when (chosen?.icon) {
            null -> calendar?.let { Mark.automatic(e, it) }
            MarkIcon.NONE -> null
            else -> Mark(chosen.icon, chosen.label)
          }
          MarkField(shown, e.title) { icon, label -> mark = CocoJson.encodeToString(EventMark.serializer(), EventMark("", icon, label)) }
        }

        if (!e.isReminder) CocoTextField(e.location, { change(e.copy(location = it)) }, label = { Text("Place") }, modifier = Modifier.fillMaxWidth())
        CocoTextField(
          e.notes, { change(e.copy(notes = it)) }, label = { Text("Notes") }, minLines = 3, modifier = Modifier.fillMaxWidth(),
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        CocoTextField(
          e.url, { change(e.copy(url = it.trim())) }, label = { Text("Link") }, modifier = Modifier.fillMaxWidth(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        SectionHeading("Colour")
        ColorPicker(e.color, { change(e.copy(color = it)) }, inherited = calendar?.color ?: PALETTE.first().first)
        SectionHeading("Alerts")
        AlertsEditor(e.alerts, e.allDay, { change(e.copy(alerts = it)) }, inherited = if (e.isReminder) null else (if (e.allDay) calendar?.allDayAlerts else calendar?.alerts).orEmpty())
      }
      ActionBar {
        PrimaryButton(enabled = !saving, modifier = Modifier.weight(1f), onClick = { if (series != null) asking = true else save(Scope.ALL) }) { Text("Save") }
      }
    }
  }

  if (leaving) FormDialog("Discard your changes?", "Discard", onConfirm = { leaving = false; onClose() }, onDismiss = { leaving = false }, dismiss = "Keep editing", danger = true) {
    Text("What you changed here is not saved.")
  }
  if (asking) {
    // A new rule or another calendar is for more than one occurrence.
    val oneAlone = draft?.rrule == original?.rrule && draft?.calendarId == original?.calendarId
    ScopeDialog("Change which events?", listOfNotNull(Scope.THIS.takeIf { oneAlone }, Scope.FOLLOWING, Scope.ALL), onDismiss = { asking = false }) {
      asking = false
      save(it)
    }
  }
}

/**
 * The start the repeat rule is described from: the series' own for a replaced (perhaps moved) occurrence, as many days on
 * as the person has moved it in the editor.
 */
internal fun ruleStart(draft: Event, opened: Event, target: Occurrence?): String {
  val series = target?.replaced() ?: return draft.start
  val day = Zones.dayOf(series.start) + Zones.dayOf(draft.start) - Zones.dayOf(opened.start)
  return Zones.isoDay(day) + series.start.drop(10)
}

/** The series, when this occurrence has a row of its own. */
private fun Occurrence.replaced(): Event? = series?.takeIf { it.id != event.id }

/** A new event without a chosen time starts at the next half hour of today, else at nine. */
private fun defaultMinute(day: Long, zone: String): Int {
  val local = Zones.toLocal(System.currentTimeMillis(), zone)
  if (day != Zones.dayOf(local)) return 9 * 60
  val minute = Math.floorMod(Zones.wallMinutes(local), 1440L).toInt()
  return minOf((minute / 30 + 1) * 30, 23 * 60)
}

/** All-day, start and end; of a reminder its one moment. Moving the start moves the end. */
@Composable
private fun EditorTimes(e: Event, phoneZone: String, change: (Event) -> Unit) {
  val use24 = use24Hour()
  val startDay = Zones.dayOf(e.start)
  fun minute(local: String) = Math.floorMod(Zones.wallMinutes(local), 1440L).toInt()
  if (e.isReminder) {
    CalendarDateField(pickedDay(startDay), { change(Draft.withStart(e, Zones.wallText(it.dayNumber() * 1440 + minute(e.start)))) }, label = "Day", allowNoYear = false)
    TimeField(minute(e.start), { change(Draft.withStart(e, Zones.wallText(startDay * 1440 + it))) }, use24, Modifier.fillMaxWidth(), "Time")
    ZoneNote(e, phoneZone)
    return
  }
  SwitchRow("All day", e.allDay, { change(Draft.withAllDay(e, it)) })
  if (e.allDay) {
    CalendarDateField(pickedDay(startDay), { change(Draft.withStart(e, Zones.isoDay(it.dayNumber()))) }, label = "Starts", allowNoYear = false)
    CalendarDateField(
      pickedDay(Zones.dayOf(e.end) - 1), { change(e.copy(end = Zones.isoDay(maxOf(it.dayNumber(), startDay) + 1))) },
      label = "Ends", allowNoYear = false,
    )
  } else {
    val endDay = Zones.dayOf(e.end)
    CalendarDateField(pickedDay(startDay), { change(Draft.withStart(e, Zones.wallText(it.dayNumber() * 1440 + minute(e.start)))) }, label = "Starts", allowNoYear = false)
    TimeField(minute(e.start), { change(Draft.withStart(e, Zones.wallText(startDay * 1440 + it))) }, use24, Modifier.fillMaxWidth(), "Start time")
    fun ends(at: Long) = change(e.copy(end = Zones.wallText(maxOf(at, Zones.wallMinutes(e.start)))))
    CalendarDateField(pickedDay(endDay), { ends(it.dayNumber() * 1440 + minute(e.end)) }, label = "Ends", allowNoYear = false)
    TimeField(minute(e.end), { ends(endDay * 1440 + it) }, use24, Modifier.fillMaxWidth(), "End time")
    ZoneNote(e, phoneZone)
  }
}

@Composable
private fun ZoneNote(e: Event, phoneZone: String) {
  if (e.timeZone != phoneZone) Text("Times are in ${e.timeZone}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

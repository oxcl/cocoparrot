package app.coco.calendar.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.AlertText
import app.coco.calendar.core.CalendarKind
import app.coco.core.handover.AppLink
import app.coco.calendar.core.Draft
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventStatus
import app.coco.calendar.core.EventText
import app.coco.calendar.core.MeetingLink
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.Response
import app.coco.calendar.core.Scope
import app.coco.calendar.core.dateCalendar
import app.coco.calendar.data.Saved
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.ui.ActionBar
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.EmptyState
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Found(val occurrence: Occurrence?)

/** Everything about one occurrence, and at the bottom what to do with it. */
@Composable
fun EventScreen(id: String, at: String?, onBack: () -> Unit, onEdit: (Occurrence) -> Unit, onDuplicate: (Occurrence) -> Unit) {
  val agenda = rememberAgenda()
  val found by produceState<Found?>(null, agenda, id, at) {
    val a = agenda ?: return@produceState
    value = withContext(Dispatchers.Default) { Found(a.find(id, at, System.currentTimeMillis())) }
  }
  val o = found?.occurrence
  Scaffold(
    topBar = { CocoTopBar(if (o?.event?.isReminder == true) "Reminder" else "Event", onBack) },
    bottomBar = { if (o != null) { if (o.calendar.isOwn) OwnActions(o, onBack, onEdit) else if (o.calendar.kind != CalendarKind.PILLS) CopyAction(o, onBack) } },
  ) { padding ->
    Column(
      Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      if (o != null) Details(o, agenda!!, onDuplicate) else if (found != null) EmptyState("This is no longer there")
    }
  }
}

@Composable
private fun Details(o: Occurrence, agenda: Agenda, onDuplicate: (Occurrence) -> Unit) {
  val e = o.event
  val context = LocalContext.current
  PaddedCard {
    Row(horizontalArrangement = spaced) {
      Column(Modifier.padding(top = 7.dp)) { ColorDot(o.color, 16) }
      Column {
        Text(shownTitle(o), style = MaterialTheme.typography.headlineSmall)
        if (e.isDone) Text("Done", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (e.status == EventStatus.TENTATIVE) Text("Tentative", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (e.status == EventStatus.CANCELLED) Text("Cancelled", color = MaterialTheme.colorScheme.error)
      }
    }
    Times(o, agenda.zone)
    e.person?.let { person ->
      // The date in the calendar it is counted in, first.
      val calendar = person.dateCalendar
      val year = person.year?.let { " $it" }.orEmpty()
      val name = when (person.kind) {
        "birthday" -> "Birthday"
        "anniversary" -> "Anniversary"
        "death" -> "Passed away"
        else -> person.label.ifBlank { "Date" }
      }
      Fact(name, "${person.day} ${Cal.monthName(calendar, person.month)}$year (${calendar.displayName})")
    }
    o.series?.let { Fact("Repeats", repeatText(it.rrule, it.start, it.timeZone.takeUnless { _ -> it.allDay })) }
    MeetingLink.of(e)?.let { link -> PrimaryButton(onClick = { context.view(link) }) { Text("Join") } }
  }
  if (e.location.isNotBlank() || e.url.isNotBlank() || e.notes.isNotBlank()) PaddedCard {
    if (e.location.isNotBlank()) {
      Fact("Place", e.location)
      SecondaryButton(onClick = { context.view("geo:0,0?q=" + Uri.encode(e.location)) }) { Text("Open in maps") }
    }
    if (e.url.isNotBlank()) Fact("Link", linked(e.url))
    if (e.notes.isNotBlank()) Fact("Notes", linked(e.notes))
  }
  if (o.calendar.kind == CalendarKind.EXTERNAL && e.response != null) Answer(e)
  if (e.attendees.isNotEmpty() || e.organizer != null) PaddedCard {
    e.organizer?.let { Fact("Organised by", it.name.ifBlank { it.email }) }
    if (e.attendees.isNotEmpty()) Label("Guests")
    e.attendees.forEach { guest ->
      Column {
        Text(guest.name.ifBlank { guest.email } + if (guest.self) " (you)" else "")
        Text(answerText(guest.status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
  PaddedCard {
    Fact("Calendar", listOfNotNull(o.calendar.name, o.calendar.accountEmail).joinToString("\n"))
    if (o.calendar.isOwn) {
      val use24 = use24Hour()
      Fact("Alerts", agenda.snapshot.alertsOf(e).joinToString("\n") { AlertText.of(it, o.allDay, use24) }.ifEmpty { "None" })
    }
  }
  if (o.calendar.kind != CalendarKind.PILLS) {
    val repo = rememberRepo()
    val scope = rememberCoroutineScope()
    MarkField(o.mark, e.title) { icon, label -> scope.launch { repo.setMark(e, icon, label) } }
  }
  if (o.calendar.isOwn) {
    val scope = rememberCoroutineScope()
    ChipRow {
      SecondaryButton(onClick = { onDuplicate(o) }) { Text("Duplicate") }
      SecondaryButton(onClick = { scope.launch { share(context, o) } }) { Text("Share as .ics") }
    }
  } else if (o.calendar.kind == CalendarKind.PILLS) {
    remember { AppLink.find(context, AppLink.APP).firstNotNullOfOrNull { app -> app.packageName.takeIf { "pills" in it }?.let(context.packageManager::getLaunchIntentForPackage) } }
      ?.let { pills -> SecondaryButton(onClick = { context.startActivity(pills) }) { Text("Open Coco Pills") } }
  } else {
    OwnAlerts(o, agenda)
    e.link?.takeIf { it.startsWith("https://") }?.let { link ->
      SecondaryButton(onClick = { context.view(link) }) { Text(if (o.calendar.provider == "microsoft") "Open in Outlook" else "Open in Google Calendar") }
    }
  }
}

private fun answerText(response: Response) = when (response) {
  Response.ACCEPTED -> "Yes"
  Response.TENTATIVE -> "Maybe"
  Response.DECLINED -> "No"
  Response.NEEDS_ACTION -> "No answer yet"
}

/** When it is, every date in both calendars. */
@Composable
private fun Times(o: Occurrence, zone: String) {
  val use24 = use24Hour()
  @Composable fun date(day: Long, time: Long?) {
    Column {
      Text("${weekdayName(day)} ${Cal.format(Calendar.Gregorian, gregorian(day))}" + time?.let { ", ${EventText.clock(it, zone, use24)}" }.orEmpty(), style = MaterialTheme.typography.titleMedium)
      Text(Cal.format(Calendar.Jalali, shamsi(day)), color = MaterialTheme.colorScheme.primary)
    }
  }
  if (o.firstDay == o.lastDay) {
    Column {
      date(o.firstDay, null)
      Text(if (o.allDay) "All day" else EventText.times(o, zone, use24))
    }
  } else {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      date(o.firstDay, o.startAt.takeUnless { o.allDay })
      Text("to", color = MaterialTheme.colorScheme.onSurfaceVariant)
      date(EventText.endDay(o.startAt, o.endAt, o.allDay, zone), o.endAt.takeUnless { o.allDay })
    }
  }
}

@Composable
private fun Fact(label: String, value: String) = Fact(label, AnnotatedString(value))

@Composable
private fun Fact(label: String, value: AnnotatedString) {
  Column(Modifier.fillMaxWidth()) {
    Label(label)
    SelectionContainer { Text(value) }
  }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private val URL = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

/** Web addresses in [text] can be tapped. */
@Composable
private fun linked(text: String): AnnotatedString {
  val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
  return buildAnnotatedString {
    var at = 0
    for (m in URL.findAll(text)) {
      val url = m.value.trimEnd('.', ',', ';', ')', ']')
      append(text.substring(at, m.range.first))
      withLink(LinkAnnotation.Url(url, style)) { append(url) }
      at = m.range.first + url.length
    }
    append(text.substring(at))
  }
}

private fun Context.view(uri: String) {
  try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
  } catch (_: ActivityNotFoundException) {
    say("No app on this phone can open this")
  }
}

@Composable
private fun OwnActions(o: Occurrence, onBack: () -> Unit, onEdit: (Occurrence) -> Unit) {
  val repo = rememberRepo()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var deleting by remember { mutableStateOf(false) }
  fun delete(which: Scope) {
    deleting = false
    scope.launch {
      when (val result = repo.deleteEvent(o.eventId, which, o.start)) {
        is Saved.Done -> onBack()
        is Saved.Refused -> context.say(result.reason)
      }
    }
  }
  ActionBar {
    SecondaryButton(onClick = { deleting = true }, danger = true) { Text("Delete") }
    if (o.event.isReminder) {
      SecondaryButton(onClick = { onEdit(o) }) { Text("Edit") }
      PrimaryButton(onClick = {
        scope.launch {
          when (val result = repo.setDone(o.eventId, o.start, !o.event.isDone)) {
            // Done with it; one that is to be done again stays open, perhaps to be moved.
            is Saved.Done -> if (!o.event.isDone) onBack()
            is Saved.Refused -> context.say(result.reason)
          }
        }
      }, Modifier.weight(1f)) { Text(if (o.event.isDone) "Not done" else "Done") }
    } else PrimaryButton(onClick = { onEdit(o) }, Modifier.weight(1f)) { Text("Edit") }
  }
  if (deleting) {
    if (o.series != null) ScopeDialog("Delete which events?", Scope.entries, onDismiss = { deleting = false }, onPick = ::delete)
    else ConfirmDelete(if (o.event.isReminder) "Delete this reminder?" else "Delete this event?", "It is deleted on every device.", onDismiss = { deleting = false }) { delete(Scope.ALL) }
  }
}

/** The server writes the file, so it has to have the event first. */
private suspend fun share(context: Context, o: Occurrence) {
  val app = app(context)
  val file = runCatching {
    app.sync.sync()
    val ics = app.api.eventIcs(o.eventId)
    withContext(Dispatchers.IO) { File(context.cacheDir, "ics").apply { mkdirs() }.resolve("event.ics").apply { writeText(ics) } }
  }.getOrElse { return context.say("Couldn't make the file: ${it.message ?: "no connection"}") }
  val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
  val send = Intent(Intent.ACTION_SEND).setType("text/calendar").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  context.startActivity(Intent.createChooser(send, "Share event"))
}

/** "Going?" for an invitation in a Google or Outlook calendar: the answer goes to whoever invited. */
@Composable
private fun Answer(e: Event) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var answering by remember { mutableStateOf(false) }
  PaddedCard {
    Label("Going?")
    ChipRow {
      for (response in listOf(Response.ACCEPTED, Response.TENTATIVE, Response.DECLINED)) ChoiceChip(answerText(response), e.response == response, enabled = !answering, onClick = {
        answering = true
        scope.launch {
          val app = app(context)
          runCatching { app.api.respond(e.id, response); app.sync.sync() }.onFailure { context.say("Couldn't send your answer: ${it.message ?: "no connection"}") }
          answering = false
        }
      })
    }
  }
}

/** The person's own alerts for an event that is kept elsewhere (an external calendar, a birthday). */
@Composable
private fun OwnAlerts(o: Occurrence, agenda: Agenda) {
  val e = o.event
  val repo = rememberRepo()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  SectionHeading("Your alerts")
  AlertsEditor(
    agenda.snapshot.ownAlerts["${e.calendarId}:${e.seriesId ?: e.id}"]?.alerts, e.allDay,
    { alerts -> scope.launch { (repo.setOwnAlerts(e, alerts) as? Saved.Refused)?.let { context.say(it.reason) } } },
    inherited = e.alerts ?: if (e.allDay) o.calendar.allDayAlerts else o.calendar.alerts,
  )
}

/** An event that can't be edited here can be copied into the main calendar. */
@Composable
private fun CopyAction(o: Occurrence, onBack: () -> Unit) {
  val repo = rememberRepo()
  val agenda = rememberAgenda()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  ActionBar {
    PrimaryButton(modifier = Modifier.weight(1f), onClick = {
      scope.launch {
        val calendar = agenda?.snapshot?.defaultCalendar ?: return@launch context.say("You have no calendar of your own")
        when (val result = repo.createEvent(Draft.copy(o, calendar.id), agenda?.snapshot?.markToCopy(o.event))) {
          is Saved.Done -> {
            context.say("Copied to ${calendar.name}")
            onBack()
          }
          is Saved.Refused -> context.say(result.reason)
        }
      }
    }) { Text("Copy to my calendar") }
  }
}

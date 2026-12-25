package app.coco.calendar.ui

import android.content.Context
import android.text.TextDirectionHeuristics
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.CalendarApp
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.EventText
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.Scope
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.Saved
import app.coco.core.alarm.AlarmBanner
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Zones
import app.coco.core.ui.CalendarPickerDialog
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.FormDialog
import app.coco.core.ui.PickedDate
import app.coco.core.ui.SecondaryButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun app(context: Context) = context.applicationContext as CalendarApp

/** The phone's data for the screens below: the app's ([CalendarApp.repo]), or another in tests. */
val LocalRepository = staticCompositionLocalOf<CalendarRepository> { error("No repository provided") }

@Composable
fun rememberRepo(): CalendarRepository = LocalRepository.current

/** Reads everything again and returns what went wrong, if anything: the app's ([CalendarApp.refresh]), or another in tests. */
val LocalRefresh = staticCompositionLocalOf<suspend () -> String?> { error("No refresh provided") }

/** A view's refresh: whether it is going on, and [start]. */
class Refresher(private val scope: CoroutineScope, private val refresh: suspend () -> String?, private val say: (String) -> Unit) {
  var refreshing by mutableStateOf(false)
    private set

  fun start() {
    if (refreshing) return
    refreshing = true
    scope.launch {
      try {
        refresh()?.let(say)
      } finally {
        refreshing = false
      }
    }
  }
}

@Composable
fun rememberRefresher(): Refresher {
  val refresh = LocalRefresh.current
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  return remember { Refresher(scope, refresh, context::say) }
}

/** Pulling [content] down refreshes, also where it doesn't scroll (the month, the days above the hours). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Refreshable(modifier: Modifier = Modifier, refresher: Refresher = rememberRefresher(), content: @Composable () -> Unit) {
  PullToRefreshBox(refresher.refreshing, refresher::start, modifier) {
    // Takes no movement itself, only passes it on to the box around it.
    Box(Modifier.fillMaxSize().scrollable(rememberScrollableState { 0f }, Orientation.Vertical)) { content() }
  }
}

/** What happens when, kept current; null until the phone's data has been read. */
@Composable
fun rememberAgenda(): Agenda? {
  val agenda by rememberRepo().agendas.collectAsStateWithLifecycle(null)
  return agenda
}

/** The time now, looked at again twice a minute (the line of the current time, "today"). */
@Composable
fun rememberNow(): Long {
  val now by produceState(System.currentTimeMillis()) {
    while (true) {
      delay(30_000)
      value = System.currentTimeMillis()
    }
  }
  return now
}

@Composable
fun use24Hour(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

fun Context.say(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

fun colorOf(hex: String): Color = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFFD93025))

/** A calendar colour as a pale fill behind normal text. */
@Composable
fun tint(hex: String): Color = colorOf(hex).copy(alpha = 0.28f).compositeOver(CocoTheme.colors.card)

fun dayOf(now: Long, zone: String): Long = Zones.dayOf(Zones.toLocal(now, zone))

fun gregorian(day: Long): CalDate = Cal.fromDayNumber(Calendar.Gregorian, day)
fun shamsi(day: Long): CalDate = Cal.fromDayNumber(Calendar.Jalali, day)

private val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
fun weekdayName(day: Long): String = WEEKDAYS[Cal.weekday(day)]
fun weekdayShort(weekday: Int): String = WEEKDAYS[weekday].take(3)

/** Saturday and Sunday are muted. */
fun isWeekend(day: Long): Boolean = Cal.weekday(day) >= 5

/** "December 2026" and "Azar – Dey 1405" for the days [first]..[last] of the Gregorian calendar. */
fun rangeTitle(first: Long, last: Long, calendar: Calendar): String {
  val a = Cal.fromDayNumber(calendar, first)
  val b = Cal.fromDayNumber(calendar, last)
  val name = { d: CalDate -> Cal.monthName(calendar, d.m) }
  return when {
    a.y == b.y && a.m == b.m -> "${name(a)} ${a.y}"
    a.y == b.y -> "${name(a)} – ${name(b)} ${a.y}"
    else -> "${name(a)} ${a.y} – ${name(b)} ${b.y}"
  }
}

/** "All day", "15:00–16:00", or the dates of an event over several days. */
@Composable
fun timeText(o: Occurrence, zone: String): String = when {
  o.allDay && o.firstDay == o.lastDay -> "All day"
  o.allDay -> EventText.dates(o.firstDay, o.lastDay)
  else -> EventText.times(o, zone, use24Hour())
}

/** "Thursday 24 December · 3 Dey": the name of a day's block, "Today, …" for today. The year is said when it isn't this one. */
fun dayTitle(day: Long, today: Long): String {
  val year = gregorian(day).y != gregorian(today).y
  val text = "${weekdayName(day)} ${Cal.format(Calendar.Gregorian, gregorian(day), year = year)} · ${Cal.format(Calendar.Jalali, shamsi(day), year = year)}"
  return if (day == today) "Today, $text" else text
}

/** The title with a line through it once a reminder is done. */
fun shownTitle(o: Occurrence): AnnotatedString =
  AnnotatedString(o.title.ifBlank { "(No title)" }, SpanStyle(textDecoration = if (o.event.isDone) TextDecoration.LineThrough else null))

/** The circle of a reminder, to tap when it is done. */
@Composable
private fun DoneButton(o: Occurrence) {
  val repo = rememberRepo()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val done = o.event.isDone
  IconButton(onClick = { scope.launch { (repo.setDone(o.eventId, o.start, !done) as? Saved.Refused)?.let { context.say(it.reason) } } }) {
    Icon(if (done) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, if (done) "Not done" else "Done", tint = colorOf(o.color))
  }
}

/** As much of [text] as fits on one line, from its beginning: what is cut is on the right, or on the left of Persian. */
@Composable
fun OneLine(text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier) {
  val rtl = remember(text) { TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length) }
  Box(modifier.clipToBounds(), propagateMinConstraints = true) {
    Text(text, Modifier.wrapContentWidth(if (rtl) AbsoluteAlignment.Right else AbsoluteAlignment.Left, unbounded = true), style = style, maxLines = 1, softWrap = false)
  }
}

/**
 * An event in a list, inside a block of [rowGroups]: its icon or colour, the whole title, the time, the place and the calendar. A
 * reminder of our own has a circle to tap instead of the colour.
 */
@Composable
fun EventRow(o: Occurrence, zone: String, onClick: () -> Unit, date: String? = null) = CocoListRow(
  title = shownTitle(o),
  time = "",
  onClick = onClick,
  subtitle = AnnotatedString(listOfNotNull(date, timeText(o, zone)).distinct().joinToString("\n")),
  snippet = o.event.location.takeIf { it.isNotBlank() }?.let(::AnnotatedString),
  footer = o.calendar.name,
  leading = if (o.event.isReminder && o.calendar.isOwn) null else {
    {
      Box(Modifier.padding(end = 10.dp).size(20.dp), contentAlignment = Alignment.Center) { if (o.mark != null) MarkImage(o.mark.icon, 20.dp) else ColorDot(o.color) }
    }
  },
  start = if (o.event.isReminder && o.calendar.isOwn) { { DoneButton(o) } } else null,
  wrap = true,
)

/** What the phone doesn't allow yet: for loud alarms more is needed, so also when another app has one rung here. */
@Composable
fun RingBanner() {
  val app = LocalContext.current.applicationContext as? CalendarApp
  var loud by remember { mutableStateOf(false) }
  LifecycleResumeEffect(app) {
    loud = app?.appReminders?.anyLoud() == true
    onPauseOrDispose {}
  }
  AlarmBanner(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), loud)
  if (app != null) SyncStopped()
}

/** Opens the sign-in screen. */
val LocalSignIn = staticCompositionLocalOf<() -> Unit> { {} }

/** One quiet line while the server has ended the session: everything still works, but on this phone only. */
@Composable
private fun SyncStopped() {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  if ((account as? AccountState.SignedOut)?.ended == null) return
  Text(
    "Sync has stopped. Sign in again", Modifier.fillMaxWidth().clickable(onClick = LocalSignIn.current).padding(horizontal = 14.dp, vertical = 12.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
  )
}

/** What a day's block says when the day is free. */
@Composable
fun NothingPlanned() = Text("Nothing planned", Modifier.padding(horizontal = 14.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * The top of the calendar views: the period in both calendars (tap to jump to a date), Today, Search and the settings.
 * [onRefresh] is for a view that can't be pulled down.
 */
@Composable
fun CalendarTopBar(title: String, subtitle: String, onTitle: () -> Unit, onToday: () -> Unit, onSearch: () -> Unit, onSettings: () -> Unit, onRefresh: (() -> Unit)? = null) =
  CocoTopBar(title, subtitle = subtitle, onTitle = onTitle, titleAction = "Jump to a date") {
    if (onRefresh != null) IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, "Refresh") }
    IconButton(onClick = onToday) { Icon(Icons.Outlined.Today, "Today") }
    IconButton(onClick = onSearch) { Icon(Icons.Outlined.Search, "Search") }
    IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
  }

/** Jump to a date, or look up which date is which: the picker shows the chosen one in both calendars. */
@Composable
fun JumpDialog(day: Long, onDismiss: () -> Unit, onJump: (Long) -> Unit) {
  val g = gregorian(day)
  CalendarPickerDialog(
    initial = PickedDate(Calendar.Gregorian, g.m, g.d, g.y),
    onDismiss = onDismiss,
    onPick = { onJump(it.dayNumber()) },
    allowNoYear = false,
    title = "Go to date",
  )
}

/** The day number of a date picked with a year. */
fun PickedDate.dayNumber(): Long = Cal.toDayNumber(calendar, CalDate(year!!, month, day))

fun pickedDay(day: Long): PickedDate = gregorian(day).let { PickedDate(Calendar.Gregorian, it.m, it.d, it.y) }

/** "This event / this and the following / all", for saving or deleting a repeating event. */
@Composable
fun ScopeDialog(title: String, scopes: List<Scope>, onDismiss: () -> Unit, onPick: (Scope) -> Unit) {
  FormDialog(title, confirm = null, onConfirm = {}, onDismiss = onDismiss) {
    scopes.forEach { scope ->
      val text = when (scope) {
        Scope.THIS -> "This event"
        Scope.FOLLOWING -> "This and the following events"
        Scope.ALL -> "All events"
      }
      SecondaryButton({ onPick(scope) }, Modifier.fillMaxWidth()) { Text(text) }
    }
  }
}

/** A calendar's colour as a dot. */
@Composable
fun ColorDot(hex: String, size: Int = 14) = Box(Modifier.size(size.dp).clip(CircleShape).background(colorOf(hex)))

/** Two things side by side that wrap below one another when large text makes them too wide. */
val spaced = Arrangement.spacedBy(8.dp)

package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.YearlyDate
import java.time.LocalDate

/**
 * A date chosen in a calendar: [year] is null for a yearly date whose year isn't known ("14 July", every year).
 * Month and day are numbers of [calendar].
 */
data class PickedDate(val calendar: Calendar, val month: Int, val day: Int, val year: Int?)

private fun today(): CalDate = LocalDate.now().let { CalDate(it.year, it.monthValue, it.dayOfMonth) }

/** The same day in the Gregorian calendar. */
fun PickedDate.gregorian(): PickedDate = if (calendar == Calendar.Gregorian) this else inOtherCalendar()

/** "14 July 1990", "23 Tir" (no year). */
fun PickedDate.text(): String = Cal.format(calendar, CalDate(year ?: 0, month, day), year = year != null)

/** The same day in the other calendar ("23 Tir 1369"; a date without a year is the next time it comes round). */
fun PickedDate.inOther(): String = inOtherCalendar().text()

private fun PickedDate.inOtherCalendar(): PickedDate {
  val other = if (calendar == Calendar.Jalali) Calendar.Gregorian else Calendar.Jalali
  val moved = Cal.reanchor(calendar, other, YearlyDate(month, day, year), today())
  return PickedDate(other, moved.month, moved.day, moved.year)
}

/** Whether dates are entered in the Shamsi calendar too. An app that lets the person choose provides their choice around its screens. */
val LocalShamsi = staticCompositionLocalOf { true }

/** The date in both calendars, the picked one first: "14 July 1990 · 23 Tir 1369". A line only breaks between the two. */
fun PickedDate.textBoth(): String = "${text()} ·".replace(' ', '\u00A0') + " " + inOther().replace(' ', '\u00A0')

/**
 * One tappable row showing a date (in both calendars, or in the Gregorian one without [LocalShamsi]) that opens [CalendarPickerDialog]. Use it wherever a date is
 * entered: a birthday, a due date, a start day. [value] null shows [placeholder]; [error] says under it what is wrong.
 */
@Composable
fun CalendarDateField(
  value: PickedDate?,
  onChange: (PickedDate) -> Unit,
  modifier: Modifier = Modifier,
  label: String = "Date",
  placeholder: String = "Pick a date",
  startCalendar: Calendar = Calendar.Gregorian,
  allowNoYear: Boolean = true,
  error: String? = null,
) {
  var open by remember { mutableStateOf(false) }
  PickerField(if (LocalShamsi.current) value?.textBoth() else value?.gregorian()?.text(), { open = true }, modifier, label, placeholder, icon = Icons.Outlined.DateRange, error = error)
  if (open) {
    CalendarPickerDialog(
      initial = value,
      startCalendar = startCalendar,
      allowNoYear = allowNoYear,
      title = label,
      onDismiss = { open = false },
      onPick = { open = false; onChange(it) },
    )
  }
}

private val GREGORIAN_WEEK = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
private val JALALI_WEEK = listOf("ش", "ی", "د", "س", "چ", "پ", "ج")

// A year that has every day of every month (29 February, 30 Esfand), for choosing a day without a year.
private fun leapReference(cal: Calendar) = if (cal == Calendar.Jalali) 1403 else 2024

/**
 * A date picker that shows each day in both calendars, with a button to put the other one first: a month grid with previous/next, a year list behind the
 * month title, and (with [allowNoYear]) a switch for a yearly date whose year isn't known. Switching keeps
 * the chosen day. Without [LocalShamsi] there is only the Gregorian one.
 */
@Composable
fun CalendarPickerDialog(
  initial: PickedDate?,
  onDismiss: () -> Unit,
  onPick: (PickedDate) -> Unit,
  startCalendar: Calendar = Calendar.Gregorian,
  allowNoYear: Boolean = true,
  title: String = "Date",
) {
  val shamsi = LocalShamsi.current
  @Suppress("NAME_SHADOWING") val initial = remember { if (shamsi) initial else initial?.gregorian() }
  var calendar by remember { mutableStateOf(initial?.calendar ?: if (shamsi) startCalendar else Calendar.Gregorian) }
  var selected by remember { mutableStateOf(initial) }
  var noYear by remember { mutableStateOf(allowNoYear && initial != null && initial.year == null) }
  val now = remember { today() }
  // The month on show.
  var viewYear by remember {
    mutableStateOf(initial?.year ?: if (initial != null) leapReference(initial.calendar) else Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, now)).y)
  }
  var viewMonth by remember { mutableStateOf(initial?.month ?: Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, now)).m) }
  // Which day it is in the other calendar depends on the year.
  val both = shamsi && !noYear
  var choosingYear by remember { mutableStateOf(false) }

  fun switchTo(c: Calendar) {
    if (c == calendar) return
    val s = selected
    if (s != null) {
      val moved = Cal.reanchor(calendar, c, YearlyDate(s.month, s.day, if (noYear) null else s.year), now)
      selected = PickedDate(c, moved.month, moved.day, moved.year)
      viewYear = moved.year ?: leapReference(c)
      viewMonth = moved.month
    } else {
      val t = Cal.fromDayNumber(c, Cal.toDayNumber(Calendar.Gregorian, now))
      viewYear = if (noYear) leapReference(c) else t.y
      viewMonth = t.m
    }
    calendar = c
    choosingYear = false
  }

  fun setNoYear(on: Boolean) {
    noYear = on
    choosingYear = false
    if (on) {
      viewYear = leapReference(calendar)
      selected = selected?.copy(year = null)
    } else {
      val t = Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, now))
      viewYear = t.y
      selected = selected?.copy(year = null)
    }
  }

  fun step(delta: Int) {
    var m = viewMonth + delta
    var y = viewYear
    if (m < 1) { m = 12; if (!noYear) y-- }
    if (m > 12) { m = 1; if (!noYear) y++ }
    viewMonth = m
    viewYear = y
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (allowNoYear) SwitchRow("I don't know the year", noYear, ::setNoYear)
        Row(verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f).clip(MaterialTheme.shapes.small).clickable(enabled = !noYear) { choosingYear = !choosingYear }.padding(vertical = 4.dp)) {
            Text(if (noYear) Cal.monthName(calendar, viewMonth) else "${Cal.monthName(calendar, viewMonth)} $viewYear", style = MaterialTheme.typography.titleMedium)
            if (both) Text(otherMonths(calendar, viewYear, viewMonth), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          IconButton(onClick = { step(-1) }, enabled = !choosingYear) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous month") }
          IconButton(onClick = { step(1) }, enabled = !choosingYear) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next month") }
        }
        if (choosingYear) {
          YearGrid(calendar, viewYear, now) { viewYear = it; choosingYear = false }
        } else {
          MonthGrid(calendar, viewYear, viewMonth, selected?.takeIf { it.calendar == calendar && it.month == viewMonth && (noYear || it.year == viewYear) }?.day, todayDay = todayIn(calendar, viewYear, viewMonth, now), both) { day ->
            selected = PickedDate(calendar, viewMonth, day, if (noYear) null else viewYear)
          }
        }
        // With large text the button goes under the date.
        if (shamsi) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
          Text(
            selected?.let { if (noYear) "${it.text()}\nevery year" else "${it.text()}\n${it.inOther()}" } ?: "No day chosen yet",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SecondaryButton({ switchTo(calendar.other) }, icon = Icons.Outlined.SwapVert) { Text(calendar.other.displayName) }
        }
      }
    },
    confirmButton = { TextButton(enabled = selected != null, onClick = { onPick(selected!!) }) { Text("OK") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

private fun todayIn(calendar: Calendar, year: Int, month: Int, now: CalDate): Int? =
  Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, now)).takeIf { it.y == year && it.m == month }?.d

private val Calendar.other get() = if (this == Calendar.Jalali) Calendar.Gregorian else Calendar.Jalali

/** The months of the other calendar that a month reaches into: "Azar – Dey 1405". */
private fun otherMonths(calendar: Calendar, y: Int, m: Int): String {
  val first = Cal.toDayNumber(calendar, CalDate(y, m, 1))
  val from = Cal.fromDayNumber(calendar.other, first)
  val to = Cal.fromDayNumber(calendar.other, first + Cal.daysInMonth(calendar, y, m) - 1)
  // "Dec 2026 – Jan 2027" has to fit on one line.
  fun name(d: CalDate, withYear: Boolean) = Cal.monthName(calendar.other, d.m).let { if (calendar.other == Calendar.Gregorian) it.take(3) else it } + if (withYear) " ${d.y}" else ""
  return if (from.m == to.m) name(to, true) else "${name(from, from.y != to.y)} – ${name(to, true)}"
}

@Composable
private fun MonthGrid(calendar: Calendar, year: Int, month: Int, selectedDay: Int?, todayDay: Int?, both: Boolean, onDay: (Int) -> Unit) {
  val start = Cal.weekStart(calendar)
  val names = if (calendar == Calendar.Jalali) JALALI_WEEK else GREGORIAN_WEEK // Saturday-first and Monday-first, see Cal.weekStart
  val blanks = Cal.firstColumn(calendar, year, month, start)
  val days = Cal.daysInMonth(calendar, year, month)
  val first = Cal.toDayNumber(calendar, CalDate(year, month, 1))
  // A circle, or higher than wide when large text needs it.
  val needs = with(LocalDensity.current) { 17.sp.toDp() + if (both) 12.sp.toDp() else 0.dp } + 10.dp
  val shape = if (needs > 42.dp) Modifier.height(needs) else Modifier.aspectRatio(1f)
  Column {
    Row(Modifier.fillMaxWidth()) {
      names.forEach { Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    val rows = (blanks + days + 6) / 7
    repeat(rows) { r ->
      Row(Modifier.fillMaxWidth()) {
        repeat(7) { col ->
          val day = r * 7 + col - blanks + 1
          Box(Modifier.weight(1f).then(shape).padding(1.dp), contentAlignment = Alignment.Center) {
            if (day in 1..days) {
              val on = day == selectedDay
              Box(
                Modifier.fillMaxSize().clip(CircleShape)
                  .then(if (on) Modifier.background(MaterialTheme.colorScheme.primary) else if (day == todayDay) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                  .clickable { onDay(day) },
                contentAlignment = Alignment.Center,
              ) {
                val ink = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  Text(day.toString(), style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 17.sp), color = ink)
                  if (both) Text(
                    "${Cal.fromDayNumber(calendar.other, first + day - 1).d}", Modifier.clearAndSetSemantics {}, // read aloud, a day is one number
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    color = if (on) ink else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun YearGrid(calendar: Calendar, current: Int, now: CalDate, onYear: (Int) -> Unit) {
  val thisYear = Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, now)).y
  val years = remember(calendar) { (thisYear + 10 downTo thisYear - 120).toList() }
  val state = rememberLazyGridState()
  LaunchedEffect(calendar) { state.scrollToItem((years.indexOf(current).coerceAtLeast(0) - 3).coerceAtLeast(0)) }
  LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxWidth().height(280.dp), state = state) {
    items(years) { y ->
      Box(Modifier.fillMaxWidth().padding(2.dp).clip(MaterialTheme.shapes.small).then(if (y == current) Modifier.background(MaterialTheme.colorScheme.primaryContainer) else Modifier).clickable { onYear(y) }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(y.toString(), color = if (y == current) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
      }
    }
  }
}

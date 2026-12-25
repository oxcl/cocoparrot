package app.coco.calendar.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.DayMode
import app.coco.calendar.core.RepeatForm
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Freq
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Zones
import app.coco.core.ui.CalendarDateField
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.FormDialog

/** A rule in words, as the event and the editor show it. */
fun repeatText(rrule: String?, start: String, timeZone: String?): String {
  if (rrule == null) return "Does not repeat"
  val rule = Recurrence.parse(rrule) ?: return "Repeats"
  return Recurrence.describe(Recurrence.local(rule, timeZone), start)
}

/** The usual ways to repeat an event starting at [start], and the custom editor. */
@Composable
fun RepeatDialog(rrule: String?, start: String, timeZone: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
  var custom by remember { mutableStateOf(false) }
  if (custom) {
    CustomRepeatDialog(RepeatForm.of(rrule, start), start, onDismiss) { onPick(it) }
    return
  }
  FormDialog("Repeats", confirm = null, onConfirm = {}, onDismiss = onDismiss) {
        @Composable fun choice(text: String, onClick: () -> Unit) =
          Text(text, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
        choice("Does not repeat") { onPick(null) }
        if (rrule != null && Recurrence.presets(start).none { it.rrule == rrule }) choice(repeatText(rrule, start, timeZone)) { onPick(rrule) }
        Recurrence.presets(start).forEach { preset -> choice(preset.text) { onPick(preset.rrule) } }
        choice("Custom…") { custom = true }
  }
}

private enum class Ends { NEVER, ON, AFTER }

@Composable
private fun CustomRepeatDialog(initial: RepeatForm, start: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
  var form by remember { mutableStateOf(initial) }
  val day = Zones.dayOf(start)
  val ends = if (form.count != null) Ends.AFTER else if (form.until != null) Ends.ON else Ends.NEVER
  FormDialog("Custom repeat", "OK", onConfirm = { onPick(form.rrule(start)) }, onDismiss = onDismiss) {
        NumberInput("Every", form.interval, 1..999) { form = form.copy(interval = it) }
        ChipRow {
          for ((freq, name) in listOf(Freq.DAILY to "days", Freq.WEEKLY to "weeks", Freq.MONTHLY to "months", Freq.YEARLY to "years")) {
            ChoiceChip(name, form.freq == freq, { form = form.copy(freq = freq) })
          }
        }
        if (form.freq == Freq.WEEKLY) {
          ChipRow {
            for (i in 0..6) {
              val on = i in form.weekdays
              FilterChip(on, { form = form.copy(weekdays = if (on) form.weekdays - i else form.weekdays + i) }, { Text(weekdayShort(i)) })
            }
          }
        }
        if (form.freq == Freq.MONTHLY || form.freq == Freq.YEARLY) {
          ChipRow {
            for (c in Calendar.entries) ChoiceChip(c.displayName, form.calendar == c, { form = form.copy(calendar = c) })
          }
          val date = Cal.fromDayNumber(form.calendar, day)
          val length = Cal.daysInMonth(form.calendar, date.y, date.m)
          val modes = listOfNotNull(
            DayMode.DAY,
            DayMode.WEEKDAY.takeIf { date.d <= 28 },
            DayMode.LAST_WEEKDAY.takeIf { date.d + 7 > length },
          )
          for (mode in modes) {
            val text = Recurrence.parse(form.copy(dayMode = mode, interval = 1, until = null, count = null).rrule(start))
              ?.let { Recurrence.describe(it, start) }.orEmpty()
            ChoiceChip(text, form.dayMode == mode, { form = form.copy(dayMode = mode) })
          }
        }
        Text("Ends", style = MaterialTheme.typography.titleSmall)
        ChipRow {
          ChoiceChip("Never", ends == Ends.NEVER, { form = form.copy(until = null, count = null) })
          ChoiceChip("On a date", ends == Ends.ON, { form = form.copy(until = day + 90, count = null) })
          ChoiceChip("After a number of times", ends == Ends.AFTER, { form = form.copy(until = null, count = 10) })
        }
        form.until?.takeIf { ends == Ends.ON }?.let { until ->
          CalendarDateField(pickedDay(until), { form = form.copy(until = maxOf(day, it.dayNumber())) }, label = "Last day", allowNoYear = false)
        }
        form.count?.let { count -> NumberInput("Times", count, 1..999) { form = form.copy(count = it) } }
  }
}

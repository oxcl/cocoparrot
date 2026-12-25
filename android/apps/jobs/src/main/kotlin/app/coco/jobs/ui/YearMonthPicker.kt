package app.coco.jobs.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.FormDialog
import app.coco.core.ui.PickerField
import java.time.LocalDate

// Months and years of a career are Gregorian only: they go on CVs. Every other date is entered with core:ui's CalendarDateField.

private val YEARS: List<Int> get() = LocalDate.now().year.let { (it + 8 downTo it - 60).toList() }

/** A month of a year, `YYYY-MM`: pick the year, then the month. With [yearAlone] the year is enough: `YYYY`. */
@Composable
fun MonthField(label: String, value: String?, yearAlone: Boolean = false, onChange: (String?) -> Unit) {
  var open by remember { mutableStateOf(false) }
  PickerRow(label, value?.let(::monthText), if (yearAlone) "Pick a month or a year" else "Pick a month", onOpen = { open = true }, onClear = { onChange(null) })
  if (!open) return
  fun pick(chosen: String) {
    open = false
    onChange(chosen)
  }
  var year by remember { mutableStateOf(value?.substringBefore('-')?.toIntOrNull()) }
  PickerDialog(year?.let { "$label: $it" } ?: "$label: which year?", onDismiss = { open = false }, onBack = if (year == null) null else ({ year = null })) {
    val y = year
    if (y == null) Chips(YEARS.map { it.toString() }, null) { year = YEARS[it] }
    else {
      Chips((1..12).map { Cal.monthName(Calendar.Gregorian, it) }, value?.takeIf { it.startsWith("$y-") }?.substringAfter('-')?.toIntOrNull()?.minus(1)) {
        pick("%04d-%02d".format(java.util.Locale.ROOT, y, it + 1))
      }
      if (yearAlone) TextButton(onClick = { pick("$y") }) { Text("Only the year $y") }
    }
  }
}

/** The field, and beside it an X that empties it. */
@Composable
private fun PickerRow(label: String, text: String?, placeholder: String, onOpen: () -> Unit, onClear: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    PickerField(text, onOpen, Modifier.weight(1f), label, placeholder)
    if (text != null) IconButton(onClick = onClear) { Icon(Icons.Outlined.Clear, "Clear $label") }
  }
}

@Composable
private fun PickerDialog(title: String, onDismiss: () -> Unit, onBack: (() -> Unit)?, content: @Composable () -> Unit) =
  FormDialog(title, confirm = null, onConfirm = {}, onDismiss = onDismiss) {
    content()
    if (onBack != null) TextButton(onClick = onBack) { Text("Another year") }
  }

@Composable
private fun Chips(names: List<String>, selected: Int?, onPick: (Int) -> Unit) = ChipRow {
  names.forEachIndexed { i, name -> ChoiceChip(name, i == selected, { onPick(i) }) }
}

package app.coco.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.items.DateFilter
import app.coco.core.items.Direction
import app.coco.core.items.FilterContact
import app.coco.core.items.FilterContainer
import app.coco.core.items.SearchFilters
import java.time.LocalDate

/**
 * The search filters as a row of chips by the search field: date, contact, sent or received, unread and (with more
 * than one) the phone line or mail account. A chip opens its choices; a chosen one is tinted and its X removes it.
 *
 * [contacts] suggests people for the text typed in the contact chooser; [contactsExtra] is shown under them and may
 * call its argument to ask again (after a permission was granted).
 */
@Composable
fun SearchFilterBar(
  filters: SearchFilters,
  onChange: (SearchFilters) -> Unit,
  contacts: suspend (String) -> List<FilterContact>,
  modifier: Modifier = Modifier,
  containers: List<FilterContainer> = emptyList(),
  containerLabel: String = "Account",
  contactsExtra: (@Composable (refresh: () -> Unit) -> Unit)? = null,
) {
  var choosingContact by rememberSaveable { mutableStateOf(false) }
  var choosingRange by rememberSaveable { mutableStateOf(false) }
  Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    MenuChip(
      label = filters.date?.let { dateLabel(it, LocalDate.now()) } ?: "Date",
      active = filters.date != null,
      onRemove = { onChange(filters.copy(date = null)) },
    ) { close ->
      fun pick(date: DateFilter?) { close(); onChange(filters.copy(date = date)) }
      Choice("Any time", filters.date == null) { pick(null) }
      Choice("Today", filters.date == DateFilter.Today) { pick(DateFilter.Today) }
      Choice("Last 7 days", filters.date == DateFilter.Last7Days) { pick(DateFilter.Last7Days) }
      Choice("Last 30 days", filters.date == DateFilter.Last30Days) { pick(DateFilter.Last30Days) }
      Choice("This year", filters.date == DateFilter.ThisYear) { pick(DateFilter.ThisYear) }
      Choice("Custom range…", filters.date is DateFilter.Range) { close(); choosingRange = true }
    }
    Chip(
      label = filters.contact?.name ?: "Contact",
      active = filters.contact != null,
      onClick = { choosingContact = true },
      onRemove = { onChange(filters.copy(contact = null)) },
    )
    MenuChip(
      label = when (filters.direction) {
        Direction.Sent -> "Sent"
        Direction.Received -> "Received"
        null -> "Sent or received"
      },
      active = filters.direction != null,
      onRemove = { onChange(filters.copy(direction = null)) },
    ) { close ->
      fun pick(direction: Direction?) { close(); onChange(filters.copy(direction = direction)) }
      Choice("Sent or received", filters.direction == null) { pick(null) }
      Choice("Sent", filters.direction == Direction.Sent) { pick(Direction.Sent) }
      Choice("Received", filters.direction == Direction.Received) { pick(Direction.Received) }
    }
    Chip(
      label = "Unread",
      active = filters.unread,
      onClick = { onChange(filters.copy(unread = !filters.unread)) },
      onRemove = { onChange(filters.copy(unread = false)) },
      menu = false,
    )
    if (containers.size > 1 || filters.container != null) {
      MenuChip(
        label = filters.container?.name ?: containerLabel,
        active = filters.container != null,
        onRemove = { onChange(filters.copy(container = null)) },
      ) { close ->
        fun pick(container: FilterContainer?) { close(); onChange(filters.copy(container = container)) }
        Choice("All ${containerLabel.lowercase()}s", filters.container == null) { pick(null) }
        containers.forEach { c -> Choice(c.name, filters.container?.id == c.id) { pick(c) } }
      }
    }
  }
  if (choosingContact) {
    ContactDialog(contacts, contactsExtra, onDismiss = { choosingContact = false }) {
      choosingContact = false
      onChange(filters.copy(contact = it))
    }
  }
  if (choosingRange) {
    RangeDialog(filters.date as? DateFilter.Range, onDismiss = { choosingRange = false }) {
      choosingRange = false
      onChange(filters.copy(date = it))
    }
  }
}

/** A filter's chip: tinted with an X when [active], else (with [menu]) an arrow saying it offers choices. */
@Composable
private fun Chip(label: String, active: Boolean, onClick: () -> Unit, onRemove: () -> Unit, menu: Boolean = true) {
  FilterChip(
    selected = active,
    onClick = onClick,
    // A long name or a range of dates wraps inside its chip rather than making one wider than the screen.
    label = { Text(label, Modifier.widthIn(max = 240.dp).padding(vertical = 6.dp)) },
    modifier = Modifier.heightIn(min = 36.dp),
    shape = CocoTheme.buttonShape,
    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = active, borderColor = if (CocoTheme.colors.paper) CocoTheme.colors.divider else MaterialTheme.colorScheme.outline),
    trailingIcon = when {
      active -> {
        { Icon(Icons.Outlined.Close, "Remove $label", Modifier.clickable(onClick = onRemove).size(18.dp)) }
      }
      menu -> {
        { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(18.dp)) }
      }
      else -> null
    },
    colors = FilterChipDefaults.filterChipColors(
      containerColor = CocoTheme.colors.card,
      selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
      selectedLabelColor = MaterialTheme.colorScheme.onSurface,
      selectedTrailingIconColor = MaterialTheme.colorScheme.onSurface,
    ),
  )
}

@Composable
private fun MenuChip(label: String, active: Boolean, onRemove: () -> Unit, choices: @Composable (close: () -> Unit) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    Chip(label, active, onClick = { open = true }, onRemove = onRemove)
    DropdownMenu(open, onDismissRequest = { open = false }) { choices { open = false } }
  }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
  DropdownMenuItem(
    text = { Text(label) },
    onClick = onClick,
    trailingIcon = if (selected) {
      { Icon(Icons.Outlined.Check, "Selected", tint = MaterialTheme.colorScheme.primary) }
    } else null,
  )
}

@Composable
private fun ContactDialog(
  contacts: suspend (String) -> List<FilterContact>,
  extra: (@Composable (refresh: () -> Unit) -> Unit)?,
  onDismiss: () -> Unit,
  onPick: (FilterContact) -> Unit,
) {
  var text by rememberSaveable { mutableStateOf("") }
  var version by remember { mutableIntStateOf(0) }
  var found by remember { mutableStateOf<List<FilterContact>?>(null) }
  LaunchedEffect(text, version) { found = runCatching { contacts(text.trim()) }.getOrDefault(emptyList()) }
  val typed = text.trim()
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Contact") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CocoTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Name, number or address") }, singleLine = true)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
          items(found.orEmpty(), key = { it.value + "\n" + it.name }) { c ->
            ContactLine(c.name, c.value.takeIf { it != c.name }) { onPick(c) }
          }
          if (typed.isNotEmpty() && found.orEmpty().none { it.value.equals(typed, ignoreCase = true) }) {
            item(key = "typed") { ContactLine("Use “$typed”", null) { onPick(FilterContact(typed, typed)) } }
          }
          if (found?.isEmpty() == true && typed.isEmpty()) {
            item(key = "none") { Text("Type a name, a number or an address", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp)) }
          }
        }
        extra?.invoke { version++ }
      }
    },
    confirmButton = {},
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun ContactLine(name: String, value: String?, onClick: () -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column {
      Text(name, style = MaterialTheme.typography.bodyLarge)
      if (value != null) Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun RangeDialog(initial: DateFilter.Range?, onDismiss: () -> Unit, onPick: (DateFilter.Range) -> Unit) {
  var from by rememberSaveable(stateSaver = pickedSaver) { mutableStateOf(initial?.from?.toPicked()) }
  var to by rememberSaveable(stateSaver = pickedSaver) { mutableStateOf(initial?.to?.toPicked()) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Custom range") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CalendarDateField(from, { from = it }, label = "From", allowNoYear = false)
        CalendarDateField(to, { to = it }, label = "To", allowNoYear = false)
      }
    },
    confirmButton = {
      TextButton(enabled = from != null && to != null, onClick = {
        val a = from!!.toLocalDate()
        val b = to!!.toLocalDate()
        onPick(DateFilter.Range(minOf(a, b), maxOf(a, b)))
      }) { Text("OK") }
    },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
  )
}

/** A picked day (with its calendar) across a rotation. */
private val pickedSaver = listSaver<PickedDate?, Any>(
  save = { d -> if (d == null) emptyList() else listOf(d.calendar.name, d.month, d.day, d.year!!) },
  restore = { v -> PickedDate(Calendar.valueOf(v[0] as String), v[1] as Int, v[2] as Int, v[3] as Int) },
)

private fun LocalDate.toPicked() = PickedDate(Calendar.Gregorian, monthValue, dayOfMonth, year)

private fun PickedDate.toLocalDate(): LocalDate = LocalDate.ofEpochDay(Cal.toDayNumber(calendar, CalDate(year!!, month, day)))

/** What the date chip says; a custom range in both calendars. */
fun dateLabel(date: DateFilter, today: LocalDate): String = when (date) {
  DateFilter.Today -> "Today"
  DateFilter.Last7Days -> "Last 7 days"
  DateFilter.Last30Days -> "Last 30 days"
  DateFilter.ThisYear -> "This year"
  is DateFilter.Range -> Calendar.entries.joinToString(" · ") { rangeText(it, date.from, date.to, today) }
}

/** "14 – 20 December", with the years when they aren't this one. */
private fun rangeText(calendar: Calendar, from: LocalDate, to: LocalDate, today: LocalDate): String {
  fun day(d: LocalDate) = Cal.fromDayNumber(calendar, Cal.toDayNumber(Calendar.Gregorian, CalDate(d.year, d.monthValue, d.dayOfMonth)))
  val a = day(from)
  val b = day(to)
  val year = a.y != day(today).y || b.y != day(today).y
  return when {
    a == b -> Cal.format(calendar, a, year = year)
    a.y == b.y && a.m == b.m -> "${a.d} – ${Cal.format(calendar, b, year = year)}"
    else -> "${Cal.format(calendar, a, year = year && a.y != b.y)} – ${Cal.format(calendar, b, year = year)}"
  }
}

package app.coco.dialer.ui

import android.text.format.DateFormat
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallMissed
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Voicemail
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ListSelection
import app.coco.core.ui.LocalBarSpace
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.breakable
import app.coco.dialer.data.CallKind
import app.coco.dialer.data.PeopleIndex
import app.coco.dialer.data.Person
import app.coco.dialer.data.RecentCall
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The keys at the bottom and the last calls above them, scrolling. What is typed shows whom it finds in the calls' place. On a wide,
 * low screen the two are beside each other.
 */
@Composable
fun KeypadTab(rows: List<RecentCall>?, people: PeopleIndex?, typed: String, onTyped: (String) -> Unit, selection: ListSelection, paths: Paths) = CocoScaffold(
  topBar = { if (selection.active) SelectionTopBar(selection) else HomeBar("Keypad", paths) },
  snackbarHost = { LocalMessages.current.Host() },
) { padding ->
  BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
    val bar = LocalBarSpace.current
    val list = @Composable { modifier: Modifier -> if (typed.isEmpty()) Recents(rows, people, selection, modifier, paths) else Matches(typed, people, modifier, paths) }
    if (maxWidth > maxHeight) Row {
      list(Modifier.weight(1f))
      // The keys keep their place under a finger: a selection covers them only below.
      Dialler(typed, onTyped, Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = bar), paths)
    } else Column {
      CompositionLocalProvider(LocalBarSpace provides if (selection.active) bar else 0.dp) { list(Modifier.weight(1f)) }
      if (!selection.active) Dialler(typed, onTyped, Modifier.padding(bottom = bar), paths)
    }
  }
}

@Composable
fun HomeBar(title: String, paths: Paths) = CocoTopBar(title) { IconButton(paths.settings) { Icon(Icons.Outlined.Settings, "Settings") } }

@Composable
private fun Dialler(typed: String, onTyped: (String) -> Unit, modifier: Modifier, paths: Paths) {
  val tone = rememberKeyTones()
  // The number, the keys and the call are one thing.
  CocoCard(modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
    Column(Modifier.padding(8.dp)) {
      if (typed.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        // A long one scrolls with its end in sight: that is where the typing is.
        Text(
          typed, Modifier.weight(1f).horizontalScroll(rememberScrollState(), reverseScrolling = true).padding(start = 48.dp),
          style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
        )
        Icon(
          Icons.AutoMirrored.Outlined.Backspace, "Delete the last digit",
          Modifier.combinedClickable(onLongClickLabel = "Clear", onLongClick = { onTyped("") }) { onTyped(typed.dropLast(1)) }.padding(12.dp).size(24.dp),
        )
      }
      Keypad(
        onKey = {
          tone(it)
          onTyped(typed + it)
        },
        onHold = { key ->
          when {
            key == '0' -> true.also { onTyped("$typed+") }
            key == '1' && typed.isEmpty() -> true.also { paths.voicemail() }
            else -> false
          }
        },
      )
      PrimaryButton({ paths.call(typed) }, Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 52.dp), enabled = typed.isNotEmpty(), icon = Icons.Outlined.Call) { Text("Call") }
    }
  }
}

@Composable
private fun Recents(rows: List<RecentCall>?, people: PeopleIndex?, selection: ListSelection, modifier: Modifier, paths: Paths) {
  val context = LocalContext.current
  val today = LocalDate.now()
  val clock = remember { DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.ENGLISH) }
  CocoPagedList(
    rows.orEmpty(), key = { it.key }, modifier = modifier,
    group = { dayText(dayOf(it.last.time), today) },
    contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
    emptyText = if (rows == null) "Loading…" else "No calls yet.",
  ) { row ->
    val call = row.last
    val person = remember(people, row.number) { people?.byNumber(row.number) }
    val name = person?.title ?: row.number.ifEmpty { "Hidden number" }
    val missed = call.kind == CallKind.Missed
    CocoListRow(
      title = buildAnnotatedString {
        if (missed) withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) { append(name.breakable()) } else append(name.breakable())
        if (row.calls.size > 1) append(" (${row.calls.size})")
      },
      time = "",
      onClick = { if (selection.active) selection.toggle(row.key) else if (row.number.isNotEmpty()) paths.call(row.number) },
      onLongClick = { selection.toggle(row.key) },
      selected = selection.tick(row.key),
      snippet = AnnotatedString(listOfNotNull("${Instant.ofEpochMilli(call.time).atZone(ZoneId.systemDefault()).format(clock)} · ${kindText(call)}", call.sim).joinToString("\n")),
      wrap = true,
      leading = { Icon(iconOf(call.kind), null, Modifier.padding(end = 10.dp).size(22.dp), tint = if (missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
      end = {
        // Lower than a button of its own, so that more calls fit above the keys.
        if (!selection.active) CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
          if (person != null) IconButton({ paths.openPerson(person) }, Modifier.size(width = 48.dp, height = 36.dp)) { Icon(Icons.Outlined.PersonOutline, "Open ${person.title}") }
          else if (row.number.isNotEmpty()) IconButton({ paths.add(row.number) }, Modifier.size(width = 48.dp, height = 36.dp)) { Icon(Icons.Outlined.PersonAdd, "Add ${row.number} to contacts") }
        }
      },
    )
  }
}

/** Whom the typed digits mean, by number or by the letters on the keys; a tap calls. */
@Composable
private fun Matches(typed: String, people: PeopleIndex?, modifier: Modifier, paths: Paths) {
  val found = remember(typed, people) { people?.byKeys(typed).orEmpty().take(50) }
  CocoPagedList(
    found, key = { (p, phone) -> "${p.key} ${phone.value}" }, modifier = modifier, contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
    header = {
      if (people?.byNumber(typed) == null && typed.count { it.isDigit() } >= if (found.isEmpty()) 3 else 6) item(key = "add") {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SecondaryButton({ paths.add(typed) }, Modifier.weight(1f), icon = Icons.Outlined.PersonAdd) { Text("New contact") }
          SecondaryButton({ paths.addToContact(typed) }, Modifier.weight(1f)) { Text("Add to contact") }
        }
      }
    },
    empty = {},
  ) { (person, phone) -> NumberRow(person, phone.value, phone.label) { paths.call(phone.value) } }
}

@Composable
fun NumberRow(person: Person, number: String, label: String, onClick: () -> Unit) = CocoListRow(
  person.title.breakable(), time = label, onClick = onClick, snippet = number, wrap = true,
  leading = { CocoAvatar(person.title, Modifier.padding(end = 10.dp), size = 36.dp) },
)

private fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

fun dayText(day: LocalDate, today: LocalDate): String = when {
  day == today -> "Today"
  day == today.minusDays(1) -> "Yesterday"
  day > today.minusDays(7) -> day.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))
  day.year == today.year -> day.format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH))
  else -> day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))
}

private fun iconOf(kind: CallKind) = when (kind) {
  CallKind.Incoming -> Icons.AutoMirrored.Outlined.CallReceived
  CallKind.Outgoing -> Icons.AutoMirrored.Outlined.CallMade
  CallKind.Missed -> Icons.AutoMirrored.Outlined.CallMissed
  CallKind.Rejected -> Icons.Outlined.CallEnd
  CallKind.Blocked -> Icons.Outlined.Block
  CallKind.Voicemail -> Icons.Outlined.Voicemail
}

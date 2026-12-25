package app.coco.birthday.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.birthday.data.ANNIVERSARY
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.ContactInfo
import app.coco.birthday.data.Contacts
import app.coco.birthday.data.DEATH
import app.coco.birthday.data.OTHER
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CalendarDateField
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SearchSuggestField
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SwitchRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Add a person ([startStarred]) or edit [personId]. A new person's name is looked up in the phone's contacts as it is typed. */
@Composable
fun EditPersonScreen(personId: String?, startStarred: Boolean, onBack: () -> Unit) {
  val data = LocalData.current
  val messages = LocalMessages.current
  val everyone by data.birthdays.people.collectAsStateWithLifecycle()
  var draft by rememberDraft(PersonDraft.serializer()) {
    everyone?.firstOrNull { it.id == personId && personId != null }?.let(PersonDraft::of) ?: PersonDraft(starred = startStarred)
  }
  /** How often Save found something missing. From the first time on, what is missing is said beside its field. */
  var refused by remember { mutableIntStateOf(0) }
  var busy by remember { mutableStateOf(false) }
  val missing = draft.missing()
  fun wrong(field: String) = missing[field].takeIf { refused > 0 }

  fun save() {
    val person = draft.toDto(personId)
    if (person == null) {
      refused++
      return
    }
    busy = true
    data.scope.launch {
      try {
        data.birthdays.save(person)
        withContext(Dispatchers.Main) { onBack() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        messages.tell("Not saved. ${data.reason(e)}", problem = true)
        busy = false
      }
    }
  }

  FormScaffold(
    title = if (personId == null) "Add person" else "Edit person",
    onBack = onBack,
    bottomBar = {
      ActionBar {
        SecondaryButton(onBack, Modifier.weight(1f)) { Text("Cancel") }
        PrimaryButton(::save, Modifier.weight(1.4f), enabled = !busy) { Text(if (busy) "Saving…" else "Save") }
      }
    },
    snackbarHost = { messages.Host() },
  ) {
    NameField(draft, isNew = personId == null, wrong(NAME), Modifier.shownWhen(refused, missing.keys.firstOrNull() == NAME)) { draft = it }
    draft.dates.forEachIndexed { i, date ->
      key(date.key) {
        DateCard(
          date,
          labelWrong = wrong(labelOf(date)),
          dateWrong = wrong(dayOf(date)),
          modifier = Modifier.shownWhen(refused, missing.keys.firstOrNull().let { it == labelOf(date) || it == dayOf(date) }),
          onRemove = if (draft.dates.size > 1) ({ draft = draft.copy(dates = draft.dates - date) }) else null,
        ) { changed -> draft = draft.copy(dates = draft.dates.toMutableList().also { it[i] = changed }) }
      }
    }
    SecondaryButton({ draft = draft.withAnother() }, icon = Icons.Outlined.Add) { Text("Add another date") }
    CocoTextField(
      draft.notes, { draft = draft.copy(notes = it) }, Modifier.fillMaxWidth(),
      label = { Text("Notes") },
      supportingText = { Text("How you met, what they like, anything worth remembering.") },
      minLines = 4,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    PaddedCard { SwitchRow("Starred", draft.starred, { draft = draft.copy(starred = it) }, note = "Remind me a few days ahead too, not only on the day.") }
  }
}

/** Scrolls here when Save was [refused] once more and this is the [first] thing that is missing: it may be out of sight. */
@Composable
private fun Modifier.shownWhen(refused: Int, first: Boolean): Modifier {
  val view = remember { BringIntoViewRequester() }
  LaunchedEffect(refused) {
    if (refused == 0 || !first) return@LaunchedEffect
    withFrameNanos {} // once the message is laid out under the field
    view.bringIntoView()
  }
  return bringIntoViewRequester(view)
}

/** The name; for a new person with the phone's contacts that match it, whose dates a tap takes over. */
@Composable
private fun NameField(draft: PersonDraft, isNew: Boolean, wrong: String?, modifier: Modifier, onChange: (PersonDraft) -> Unit) {
  val context = LocalContext.current
  val everyone by LocalData.current.birthdays.people.collectAsStateWithLifecycle()
  val search = isNew && draft.contactKey == null && draft.name.isNotBlank() &&
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
  var suggestions by remember { mutableStateOf<List<ContactInfo>>(emptyList()) }
  LaunchedEffect(draft.name, search) {
    if (!search) {
      suggestions = emptyList()
      return@LaunchedEffect
    }
    delay(150)
    // Not the ones already added.
    val added = everyone.orEmpty().mapNotNull { it.contactKey }.toSet()
    suggestions = withContext(Dispatchers.IO) { runCatching { Contacts.search(context, draft.name) }.getOrDefault(emptyList()) }.filter { it.key !in added }
  }
  SearchSuggestField(
    value = draft.name,
    onValueChange = { onChange(draft.copy(name = it, contactKey = if (isNew) null else draft.contactKey)) },
    suggestions = suggestions,
    label = "Name",
    modifier = modifier,
    error = wrong,
    title = { it.name },
    subtitle = ::contactSummary,
    onSelect = { onChange(draft.from(it)) },
  )
  if (isNew && draft.contactKey != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text("From your contacts", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton({ onChange(draft.copy(contactKey = null)) }) { Text("Unlink") }
  }
}

private fun contactSummary(c: ContactInfo): String {
  val parts = listOfNotNull(c.birthday?.let { "Birthday" to it }, c.anniversary?.let { "Anniversary" to it })
    .map { (what, d) -> "$what ${Cal.format(Calendar.Gregorian, CalDate(d.year ?: 0, d.month, d.day), year = d.year != null)}" }
  return if (parts.isEmpty()) "No dates saved in the contact" else parts.joinToString("\n")
}

private val KINDS = listOf(BIRTHDAY to "Birthday", ANNIVERSARY to "Anniversary", DEATH to "Passed away", OTHER to "Other")

@Composable
private fun DateCard(date: DateDraft, labelWrong: String?, dateWrong: String?, modifier: Modifier, onRemove: (() -> Unit)?, onChange: (DateDraft) -> Unit) = PaddedCard(modifier) {
  ChipChoice("Occasion", KINDS, date.kind) { onChange(date.copy(kind = it)) }
  if (date.kind == OTHER) CocoTextField(
    date.label, { onChange(date.copy(label = it.take(MAX_LABEL))) }, Modifier.fillMaxWidth(),
    label = { Text("Name of the date") },
    placeholder = { Text("Passport renewal") },
    supportingText = labelWrong?.let { { Text(it) } },
    isError = labelWrong != null,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
  )
  CalendarDateField(date.picked, { onChange(date.with(it)) }, error = dateWrong)
  if (date.picked == null && dateWrong == null) SettingsNote("In the calendar you know it in: the other one is shown beside it.")
  if (onRemove != null) SecondaryButton(onRemove, icon = Icons.Outlined.Delete) { Text("Remove this date") }
}

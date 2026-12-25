package app.coco.dialer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.MenuField
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SwitchRow
import app.coco.dialer.data.Card
import app.coco.dialer.data.Entry
import app.coco.dialer.data.Labels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A new contact, or [id]. [start] is what is known of it already (a number from the keypad); it is added to one that is there. */
@Composable
fun EditPersonScreen(id: Long?, start: Card, onSaved: (Long?) -> Unit, onBack: () -> Unit) {
  val data = LocalData.current
  val messages = LocalMessages.current
  val people by data.people.collectAsStateWithLifecycle()
  val person = people?.people?.firstOrNull { it.id == id }
  if (id != null && person == null) return
  var draft by rememberDraft(Card.serializer()) {
    // Only what can be written is edited; what another app added to the contact is that app's.
    val own = person?.own ?: Card()
    own.copy(
      name = own.name.ifEmpty { start.name }, company = own.company.ifEmpty { start.company }, notes = own.notes.ifEmpty { start.notes },
      phones = own.phones + start.phones, emails = own.emails + start.emails,
    ).let { if (it.phones.isEmpty()) it.copy(phones = listOf(Entry("", "Mobile"))) else it }
  }
  var busy by remember { mutableStateOf(false) }
  val empty = draft.tidy().title.isEmpty()

  fun save() {
    busy = true
    data.scope.launch {
      try {
        val saved = data.save(person, draft)
        withContext(Dispatchers.Main) { onSaved(saved) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        messages.tell("Not saved. ${e.message.orEmpty()}", problem = true)
        busy = false
      }
    }
  }

  FormScaffold(
    if (id == null) "New contact" else "Edit contact", onBack,
    bottomBar = {
      ActionBar {
        SecondaryButton(onBack, Modifier.weight(1f)) { Text("Cancel") }
        PrimaryButton(::save, Modifier.weight(1.4f), enabled = !busy && !empty) { Text(if (busy) "Saving…" else "Save") }
      }
    },
    snackbarHost = { messages.Host() },
  ) {
    val words = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
    CocoTextField(draft.name, { draft = draft.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Name") }, keyboardOptions = words)
    CocoTextField(draft.company, { draft = draft.copy(company = it) }, Modifier.fillMaxWidth(), label = { Text("Company") }, keyboardOptions = words)
    Entries("Number", "Add number", draft.phones, Labels.Phones, KeyboardType.Phone) { draft = draft.copy(phones = it) }
    Entries("Email", "Add email", draft.emails, Labels.Emails, KeyboardType.Email) { draft = draft.copy(emails = it) }
    CocoTextField(
      draft.notes, { draft = draft.copy(notes = it) }, Modifier.fillMaxWidth(), label = { Text("Notes") }, minLines = 3,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    PaddedCard { SwitchRow("Starred", draft.starred, { draft = draft.copy(starred = it) }, note = "At the top of the contacts.") }
  }
}

@Composable
private fun Entries(name: String, add: String, entries: List<Entry>, labels: Labels, keyboard: KeyboardType, onChange: (List<Entry>) -> Unit) {
  fun with(i: Int, entry: Entry) = onChange(entries.toMutableList().also { it[i] = entry })
  entries.forEachIndexed { i, entry ->
    PaddedCard {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        CocoTextField(entry.value, { with(i, entry.copy(value = it)) }, Modifier.weight(1f), label = { Text(name) }, keyboardOptions = KeyboardOptions(keyboardType = keyboard), singleLine = true)
        IconButton({ onChange(entries.filterIndexed { at, _ -> at != i }) }) { Icon(Icons.Outlined.Close, "Remove") }
      }
      // A label of the person's own stays one of the choices.
      MenuField((labels.choices + entry.label).filter { it.isNotEmpty() }.distinct(), entry.label.ifEmpty { null }, { with(i, entry.copy(label = it)) }, { it }, Modifier.fillMaxWidth(), label = "Label")
    }
  }
  SecondaryButton({ onChange(entries + Entry("", labels.choices.first())) }, icon = Icons.Outlined.Add) { Text(add) }
}

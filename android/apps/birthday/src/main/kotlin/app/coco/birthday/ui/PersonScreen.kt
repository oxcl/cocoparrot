package app.coco.birthday.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.ContactDate
import app.coco.birthday.data.Contacts
import app.coco.birthday.data.DEATH
import app.coco.birthday.data.EventDto
import app.coco.birthday.data.PersonDto
import app.coco.birthday.data.SettingsDto
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.DateLeaf
import app.coco.core.ui.FormDialog
import app.coco.core.ui.IconLine
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.StarButton
import kotlinx.coroutines.launch

/** One person: each date with what is coming, the planned presents, the notes, and when to be reminded. */
@Composable
fun PersonScreen(personId: String, onEdit: () -> Unit, onBack: () -> Unit) {
  val data = LocalData.current
  val messages = LocalMessages.current
  val everyone by data.birthdays.people.collectAsStateWithLifecycle()
  val person = everyone?.firstOrNull { it.id == personId }
  var settings by remember { mutableStateOf<SettingsDto?>(null) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }

  // Without the server the page is complete but for when to be reminded.
  LaunchedEffect(Unit) { settings = runCatching { data.api.settings() }.getOrNull() }
  // Deleted here or on another device.
  LaunchedEffect(person == null) { if (person == null) onBack() }
  if (person == null) return

  Scaffold(
    topBar = {
      CocoTopBar(person.name, onBack, avatar = { CocoAvatar(person.name) }) {
        StarButton(person.starred) {
          data.scope.launch {
            runCatching { data.birthdays.setStarred(person, !person.starred) }.onFailure { messages.tell("Not saved. ${data.reason(it)}", problem = true) }
          }
        }
      }
    },
    bottomBar = {
      ActionBar {
        SecondaryButton({ confirmDelete = true }, Modifier.weight(1f), icon = Icons.Outlined.Delete, danger = true) { Text("Delete") }
        PrimaryButton(onEdit, Modifier.weight(1.4f), icon = Icons.Outlined.Edit) { Text("Edit") }
      }
    },
    snackbarHost = { messages.Host() },
  ) { padding ->
    ScrollingColumn(padding) {
      person.events.forEach { EventCard(it) }
      Presents(person)
      if (person.notes.isNotBlank()) {
        SectionHeading("Notes")
        PaddedCard { SelectionContainer { Text(person.notes) } }
      }
      settings?.let { s ->
        SectionHeading("Reminders")
        PaddedCard {
          IconLine(Icons.Outlined.NotificationsNone, reminderText(person.starred, s))
          if (!person.starred && s.daysBefore > 0) SettingsNote("Star ${person.name} to be reminded ${plural(s.daysBefore, "day")} ahead too.")
        }
      }
      person.contactKey?.let { key ->
        SectionHeading("Contact")
        PaddedCard {
          IconLine(Icons.Outlined.Contacts, "Linked to a contact on your phone.")
          person.events.firstOrNull { it.kind == BIRTHDAY }?.let(::contactDateOf)?.let { SaveToContact(key, it) }
        }
      }
    }
  }

  if (confirmDelete) ConfirmDelete("Delete ${person.name}?", DELETE_TEXT, onDismiss = { confirmDelete = false }) {
    data.scope.launch {
      // Gone from the list, the page closes by itself.
      runCatching { data.birthdays.delete(personId) }.onFailure { messages.tell("Couldn't delete. ${data.reason(it)}", problem = true) }
    }
  }
}

/** What it is and when it comes, then the day it next falls on: a leaf for each calendar, its own first. */
@Composable
private fun EventCard(e: EventDto) = PaddedCard {
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    KindTile(e.kind)
    Column(Modifier.weight(1f)) {
      Text(whenText(e.daysAway), style = MaterialTheme.typography.titleLarge)
      Text(kindName(e))
      dayAndAge(e)?.let { Text(it) }
      beganText(e)?.let { SettingsNote(it) }
    }
  }
  e.nextDate?.let(CalDate::parseIso)?.let { own ->
    val twin = Cal.convert(own, e.cal, e.cal.other)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      DateLeaf(own.d, Cal.monthName(e.cal, own.m), own.y, main = true)
      DateLeaf(twin.d, Cal.monthName(e.cal.other, twin.m), twin.y)
    }
  }
}

/** What is planned for them; a tap changes one or takes it away. Nobody plans a present for someone who passed away. */
@Composable
private fun Presents(person: PersonDto) {
  val data = LocalData.current
  val messages = LocalMessages.current
  /** The one being written: its place in the list, or the end of it for a new one. */
  var editing by rememberSaveable { mutableStateOf<Int?>(null) }
  val presents = person.presents
  if (presents.isEmpty() && person.events.any { it.kind == DEATH }) return

  SectionHeading("Planned presents", addLabel = "Add".takeIf { presents.size < MAX_PRESENTS }) { editing = presents.size }
  if (presents.isEmpty()) SettingsNote("Nothing planned yet. What you add here is in the reminders too.")
  presents.forEachIndexed { i, present -> PaddedCard(onClick = { editing = i }) { IconLine(Icons.Outlined.CardGiftcard, present) } }

  editing?.let { i ->
    val old = presents.getOrNull(i)
    var text by rememberSaveable(i) { mutableStateOf(old.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    fun save(next: List<String>) {
      busy = true
      data.scope.launch {
        runCatching { data.birthdays.save(person.copy(presents = next)) }
          .onSuccess { editing = null }
          .onFailure { messages.tell("Not saved. ${data.reason(it)}", problem = true) }
        busy = false
      }
    }
    FormDialog(
      if (old == null) "Plan a present" else "Planned present",
      confirm = "Save",
      onConfirm = { save(if (old == null) presents + text.trim() else presents.toMutableList().also { it[i] = text.trim() }) },
      onDismiss = { editing = null },
      enabled = !busy && text.isNotBlank(),
    ) {
      CocoTextField(
        text, { text = it.take(MAX_PRESENT) }, Modifier.fillMaxWidth(),
        label = { Text("What to get ${person.name}") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
      )
      if (old != null) SecondaryButton({ save(presents.filterIndexed { at, _ -> at != i }) }, enabled = !busy, icon = Icons.Outlined.Delete, danger = true) { Text("Remove") }
    }
  }
}

/** What the server takes. */
private const val MAX_PRESENTS = 20
private const val MAX_PRESENT = 200

@Composable
private fun SaveToContact(key: String, date: ContactDate) {
  val context = LocalContext.current.applicationContext
  val data = LocalData.current
  val messages = LocalMessages.current
  if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) return
  SecondaryButton({
    data.scope.launch {
      runCatching { Contacts.addBirthday(context, key, date) }
        .onSuccess { added -> if (added) messages.tell("Saved to the contact") else messages.tell("The contact already has a birthday, or can't be found", problem = true) }
        .onFailure { messages.tell("Couldn't write to the contact", problem = true) }
    }
  }) { Text("Save birthday to the contact") }
}

/** The date to write into a phone contact, or null when it has no exact Gregorian day. */
private fun contactDateOf(e: EventDto): ContactDate? = when {
  e.cal == Calendar.Gregorian -> ContactDate(e.month, e.day, e.year)
  // Contacts hold Gregorian dates: a Shamsi birthday goes in when its year is known (then it is one exact day).
  e.year == null -> null
  else -> Cal.convert(CalDate(e.year, e.month, e.day), e.cal, Calendar.Gregorian).let { ContactDate(it.m, it.d, it.y) }
}

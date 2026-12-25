package app.coco.dialer.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.StarButton
import app.coco.dialer.data.Entry
import kotlinx.coroutines.launch

/** One contact: every number with a call and a message, the addresses, the notes. */
@Composable
fun PersonScreen(id: Long, onEdit: () -> Unit, onCall: (String) -> Unit, onBack: () -> Unit) {
  val data = LocalData.current
  val messages = LocalMessages.current
  val people by data.people.collectAsStateWithLifecycle()
  val person = people?.people?.firstOrNull { it.id == id }
  val signedIn by data.signedIn.collectAsStateWithLifecycle()
  var confirm by rememberSaveable { mutableStateOf(false) }
  // Deleted here, on the web or by another app. Not while they are still being read.
  LaunchedEffect(people, person == null) { if (people != null && person == null) onBack() }
  if (person == null) return
  val card = person.card
  val context = LocalContext.current
  fun open(uri: Uri, nothing: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, uri)) }.onFailure { messages.tell(nothing, problem = true) }
  }

  Scaffold(
    topBar = {
      CocoTopBar(person.title, onBack, subtitle = card.company.takeIf { it != person.title }, avatar = { CocoAvatar(person.title) }) {
        StarButton(card.starred) {
          data.scope.launch { runCatching { data.star(listOf(person), !card.starred) }.onFailure { messages.tell("Not saved. ${it.message.orEmpty()}", problem = true) } }
        }
      }
    },
    bottomBar = {
      if (person.editable) ActionBar {
        SecondaryButton({ confirm = true }, Modifier.weight(1f), icon = Icons.Outlined.Delete, danger = true) { Text("Delete") }
        PrimaryButton(onEdit, Modifier.weight(1.4f), icon = Icons.Outlined.Edit) { Text("Edit") }
      }
    },
    snackbarHost = { messages.Host() },
  ) { padding ->
    ScrollingColumn(padding) {
      card.phones.forEach { phone ->
        Way(phone, onClick = { onCall(phone.value) }) {
          IconButton({ onCall(phone.value) }) { Icon(Icons.Outlined.Call, "Call ${phone.value}") }
          IconButton({ open(Uri.fromParts("smsto", phone.value, null), "There is no app for messages") }) { Icon(Icons.AutoMirrored.Outlined.Message, "Message ${phone.value}") }
        }
      }
      card.emails.forEach { email ->
        val write = { open(Uri.fromParts("mailto", email.value, null), "There is no app for mail") }
        Way(email, onClick = { write() }) { IconButton({ write() }) { Icon(Icons.Outlined.MailOutline, "Write to ${email.value}") } }
      }
      if (card.phones.isEmpty() && card.emails.isEmpty()) SettingsNote("No number or address yet.")
      if (card.notes.isNotEmpty()) {
        SectionHeading("Notes")
        PaddedCard { SelectionContainer { Text(card.notes) } }
      }
      if (!person.editable) SettingsNote("This contact belongs to another app or the SIM card, so it can only be changed there.")
    }
  }

  if (confirm) ConfirmDelete("Delete ${person.title}?", deleteText(signedIn), onDismiss = { confirm = false }) {
    // Gone from the list, the page closes by itself.
    data.scope.launch { runCatching { data.delete(listOf(person)) }.onFailure { messages.tell("Couldn't delete. ${it.message.orEmpty()}", problem = true) } }
  }
}

@Composable
private fun Way(entry: Entry, onClick: () -> Unit, buttons: @Composable () -> Unit) = PaddedCard(onClick = onClick) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Column(Modifier.weight(1f)) {
      if (entry.label.isNotEmpty()) Text(entry.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(entry.value, style = MaterialTheme.typography.bodyLarge)
    }
    buttons()
  }
}

package app.coco.birthday.ui

import android.Manifest
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.coco.birthday.data.Contacts
import kotlinx.coroutines.launch

/** Importing the dates saved in the phone's contacts; [running] while it does. How it went is told at the bottom. */
class ContactImport(val running: Boolean, val start: () -> Unit)

@Composable
fun rememberContactImport(): ContactImport {
  val context = LocalContext.current.applicationContext
  val data = LocalData.current
  val messages = LocalMessages.current
  var running by remember { mutableStateOf(false) }
  val gate = rememberPermissionGate(Manifest.permission.READ_CONTACTS, whyNeeded = "Allow contacts to import their birthdays")
  return ContactImport(running) {
    gate {
      running = true
      // The app's scope: leaving the screen doesn't stop an import half way.
      data.scope.launch {
        runCatching {
          val found = Contacts.withDates(context)
          if (found.isEmpty()) "None of your contacts has a birthday saved"
          else data.birthdays.import(found.map(Contacts::toPerson)).let { "Added ${it.created}. Already there: ${it.skipped}." }
        }.onSuccess { messages.tell(it) }.onFailure { messages.tell("Import failed. ${data.reason(it)}", problem = true) }
        running = false
      }
    }
  }
}

/** Offers the import once per account, on the first start. Later it is in the settings. */
@Composable
fun ContactImportOffer() {
  val birthdays = LocalData.current.birthdays
  val import = rememberContactImport()
  var open by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) { if (birthdays.takeImportOffer()) open = true }
  if (!open) return
  AlertDialog(
    onDismissRequest = { open = false },
    title = { Text("Import from contacts?") },
    text = { Text("Birthdays and anniversaries saved in your phone's contacts can be added now. You can also do this later in Settings.") },
    confirmButton = { TextButton({ open = false; import.start() }) { Text("Import") } },
    dismissButton = { TextButton({ open = false }) { Text("Not now") } },
  )
}

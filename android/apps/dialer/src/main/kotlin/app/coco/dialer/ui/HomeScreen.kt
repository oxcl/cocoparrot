package app.coco.dialer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.BottomTab
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.rememberListSelection
import app.coco.dialer.data.Person
import app.coco.dialer.data.recents
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

const val KEYPAD = 0
const val CONTACTS = 1
const val SETTINGS = 2

/** Where the screens lead. */
class Paths(
  val openPerson: (Person) -> Unit,
  /** A new contact with this number (or none). */
  val add: (number: String) -> Unit,
  /** This number for a contact that is there already. */
  val addToContact: (number: String) -> Unit,
  val signIn: () -> Unit,
  val account: () -> Unit,
  /** Asks to be the phone's phone app. */
  val makePhoneApp: () -> Unit,
  val call: (number: String) -> Unit,
  val voicemail: () -> Unit,
)

/** The tabs: the keypad with the last calls above it, the contacts, and the settings. [typed] is the number on the keypad. */
@Composable
fun HomeScreen(tab: Int, onTab: (Int) -> Unit, typed: String, onTyped: (String) -> Unit, paths: Paths) {
  val data = LocalData.current
  val messages = LocalMessages.current
  val people by data.people.collectAsStateWithLifecycle()
  val calls by data.calls.collectAsStateWithLifecycle()
  val signedIn by data.signedIn.collectAsStateWithLifecycle()
  var query by rememberSaveable { mutableStateOf("") }
  // Whether the keys are unfolded.
  var keys by rememberSaveable { mutableStateOf(true) }
  var confirm by remember { mutableStateOf<List<Person>>(emptyList()) }

  LifecycleResumeEffect(tab) {
    val seen = if (tab == KEYPAD) data.scope.launch { data.phone.markCallsSeen() } else null
    onPauseOrDispose { seen?.cancel() }
  }

  val rows = remember(calls) { calls?.let { recents(it) { t -> Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate() } } }
  val found = remember(people, query) { people?.search(query) }
  val callKeys = remember(rows, tab, typed) { if (tab == KEYPAD && typed.isEmpty()) rows.orEmpty().map { it.key } else emptyList() }
  val personKeys = remember(found, tab) { if (tab == CONTACTS) found.orEmpty().map { it.key } else emptyList() }
  val callSelection = rememberListSelection(callKeys)
  val personSelection = rememberListSelection(personKeys)

  fun change(failed: String, block: () -> Unit) {
    data.scope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        messages.tell("$failed. ${e.message.orEmpty()}".trim(), problem = true)
      }
    }
  }

  val chosen = found.orEmpty().filter { it.key in personSelection }
  val actions = when {
    callSelection.active -> listOf(
      callSelection.allAction(callKeys),
      SelectionAction("Delete", Icons.Outlined.Delete, danger = true) {
        val targets = rows.orEmpty().filter { it.key in callSelection }
        change("Couldn't delete") { data.deleteCalls(targets) }
        callSelection.clear()
      },
    )
    personSelection.active -> {
      val allStarred = chosen.all { it.card.starred }
      listOf(
        personSelection.allAction(personKeys),
        SelectionAction(if (allStarred) "Unstar" else "Star", Icons.Outlined.StarBorder) {
          change("Not saved") { data.star(chosen, !allStarred) }
          personSelection.clear()
        },
        SelectionAction("Delete", Icons.Outlined.Delete, danger = true, enabled = chosen.any { it.editable }) { confirm = chosen.filter { it.editable } },
      )
    }
    else -> null
  }

  val tabs = listOf(BottomTab("Keypad", Icons.Outlined.Dialpad), BottomTab("Contacts", Icons.Outlined.Contacts), BottomTab("Settings", Icons.Outlined.Settings))
  TabbedHome(tabs, tab, { onTab(it); callSelection.clear(); personSelection.clear() }, actions, onTap = { if (it == KEYPAD) keys = true }) { shown ->
    when (shown) {
      KEYPAD -> KeypadTab(rows, people, typed, onTyped, keys, { keys = it }, callSelection, paths)
      CONTACTS -> ContactsTab(found, people, query, { query = it }, personSelection, onStar = { change("Not saved") { data.star(listOf(it), !it.card.starred) } }, paths)
      else -> SettingsTab(paths)
    }
  }

  if (confirm.isNotEmpty()) {
    val targets = confirm
    ConfirmDelete(if (targets.size == 1) "Delete ${targets.single().title}?" else "Delete ${targets.size} contacts?", deleteText(signedIn), onDismiss = { confirm = emptyList() }) {
      personSelection.clear()
      change("Couldn't delete") { data.delete(targets) }
    }
  }
}

fun deleteText(signedIn: Boolean) = if (signedIn) "Gone from this phone and from the web. This can't be undone." else "This can't be undone."

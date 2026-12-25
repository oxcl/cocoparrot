package app.coco.calendar.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.CalendarApp
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.ui.FormDialog
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import kotlinx.coroutines.launch

/** What happens to the calendar on this phone when the person signs out: true keeps it, null doesn't sign out. */
@Composable
fun SignOutDialog(onAnswer: (Boolean?) -> Unit) {
  val repo = rememberRepo()
  val unsent by produceState(false) { value = repo.hasUnsent() }
  KeepDialog(
    "Sign out?",
    "Your own calendars can stay on this phone. Google and Outlook calendars, birthdays and pills come from the server and go." +
      if (unsent) "\n\nSome changes haven't been sent to the server yet. Removing loses them." else "",
    keep = "Keep on this phone", remove = "Remove from this phone", later = "Cancel", onAnswer = onAnswer,
  )
}

/** Signed in, but the calendar here is another account's: nothing is synced before the person says what happens to it. */
@Composable
fun AnothersDataDialog(app: CalendarApp) {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val owner by app.repo.owner.collectAsStateWithLifecycle()
  val user = (account as? AccountState.SignedIn)?.user ?: return
  // Not now: asked again at the next start.
  var later by remember(user) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  if (later || !app.isAnothers(owner)) return
  KeepDialog(
    "Whose calendar is this?",
    "The events on this phone are from another account. Nothing is synced until you choose.",
    keep = "Add them to ${user.username}", remove = "Remove them from this phone", later = "Not now",
  ) { keep -> if (keep == null) later = true else scope.launch { app.takeOver(keep) } }
}

@Composable
private fun KeepDialog(title: String, text: String, keep: String, remove: String, later: String, onAnswer: (Boolean?) -> Unit) {
  FormDialog(title, confirm = null, onConfirm = {}, onDismiss = { onAnswer(null) }, dismiss = later) {
    Text(text)
    PrimaryButton(onClick = { onAnswer(true) }, Modifier.fillMaxWidth()) { Text(keep) }
    SecondaryButton(onClick = { onAnswer(false) }, Modifier.fillMaxWidth(), danger = true) { Text(remove) }
  }
}

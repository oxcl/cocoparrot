package app.coco.pills.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.auth.AccountState
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.FormDialog
import app.coco.core.ui.PaddedCard

/** The row for having the pills on other devices too, while nobody is signed in. [onClick] opens the sign-in. */
@Composable
fun SyncRow(account: AccountState.SignedOut, onClick: () -> Unit, modifier: Modifier = Modifier) = PaddedCard(modifier, onClick) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f)) {
      Text("Sync", style = MaterialTheme.typography.bodyLarge)
      Text(
        if (account.ended != null) "You were signed out. Your pills are still here; sign in again to sync them."
        else "Off. Your pills are only on this phone.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

private const val UNSENT = " Some changes haven't reached the server yet and may be lost."

/** Signing out: [onChoose] hears whether the pills stay on this phone. [unsent]: some changes are only here. */
@Composable
fun SignOutDialog(unsent: Boolean, onDismiss: () -> Unit, onChoose: (keep: Boolean) -> Unit) = KeepOrRemoveDialog(
  "Sign out?",
  keep = "Your pills stay here and go on reminding you, without syncing.",
  remove = "They stay on the server and your other devices." + if (unsent) UNSENT else "",
  confirm = "Sign out", onDismiss, onChoose,
)

/** [username] signed in, and the pills here are another account's. Dismissing it signs out again. */
@Composable
fun OtherAccountDialog(username: String, unsent: Boolean, onDismiss: () -> Unit, onChoose: (keep: Boolean) -> Unit) = KeepOrRemoveDialog(
  "The pills on this phone are from another account",
  keep = "They are added to the pills of $username.",
  remove = "The other account keeps them on its server." + if (unsent) UNSENT else "",
  confirm = "Continue", onDismiss, onChoose,
)

@Composable
private fun KeepOrRemoveDialog(title: String, keep: String, remove: String, confirm: String, onDismiss: () -> Unit, onChoose: (keep: Boolean) -> Unit) {
  var keeps by rememberSaveable { mutableStateOf(true) }
  FormDialog(title, confirm, onConfirm = { onChoose(keeps) }, onDismiss = onDismiss, danger = !keeps) {
    ChoiceCard("Keep on this phone", keep, selected = keeps, onClick = { keeps = true })
    ChoiceCard("Remove from this phone", remove, selected = !keeps, onClick = { keeps = false })
  }
}

package app.coco.core.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.common.CocoTime
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.breakable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The row in an app's settings that stands for the Coco account: who is signed in. [onClick] opens [CocoAccountScreen],
 * which holds everything else.
 */
@Composable
fun CocoAccountRow(account: CocoAccount, onClick: () -> Unit) {
  val state by account.state.collectAsStateWithLifecycle()
  val user = (state as? AccountState.SignedIn)?.user ?: return
  PaddedCard(onClick = onClick) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("Signed in as ${user.username.breakable()}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/**
 * The "Coco account" page, a destination of its own behind [CocoAccountRow]: who is signed in, two-step verification, the
 * server, change password, sign out, and the signed-in devices (each can be signed out remotely). [onSignOut] does the
 * product's cleanup and then calls [CocoAccount.signOut]. [onBack] leaves the page; it is also called when nobody is
 * signed in any more, so that the page doesn't stay behind. [what] is what the app also has without an account
 * ("birthdays"): signing out then asks whether it stays on the phone, else `remove` is true; [unsent] is whether some
 * of it is only on this phone yet, which removing, or signing out without [what], would lose. [ownServer] is about a server the app set up itself
 * (core:cloud), whose owner has no password. [more] are further sections. With [signedOut] the page is also there without an
 * account, and shows that instead.
 */
@Composable
fun CocoAccountScreen(account: CocoAccount, onBack: () -> Unit, onSignOut: suspend (remove: Boolean) -> Unit, what: String? = null, ownServer: (@Composable ColumnScope.() -> Unit)? = null, hasPassword: Boolean = ownServer == null,
  unsent: suspend () -> Boolean = { false }, title: String = "Coco account", more: @Composable ColumnScope.() -> Unit = {}, signedOut: (@Composable ColumnScope.() -> Unit)? = null) {
  val state by account.state.collectAsStateWithLifecycle()
  val user = (state as? AccountState.SignedIn)?.user
  if (user == null) {
    if (signedOut == null) LaunchedEffect(Unit) { onBack() }
    else FormScaffold(title, onBack) { signedOut(); more() }
    return
  }
  FormScaffold(title, onBack) {
    AccountContents(account, user, onSignOut, what, unsent, hasPassword = hasPassword) { details, devices ->
      PaddedCard(content = details)
      ownServer?.let { SettingsSection("Your server", it) }
      more()
      SettingsSection("Signed-in devices", devices)
    }
  }
}

/**
 * Everything of [CocoAccountScreen] as one section of the settings screen itself, for the apps that haven't switched to
 * [CocoAccountRow] and the page yet. It goes when the last app has switched.
 */
@Composable
fun CocoAccountSection(account: CocoAccount, onSignOut: suspend (remove: Boolean) -> Unit) {
  val state by account.state.collectAsStateWithLifecycle()
  val user = (state as? AccountState.SignedIn)?.user ?: return
  AccountContents(account, user, onSignOut) { details, devices ->
    SettingsSection("Coco account") {
      details()
      Text("Signed-in devices", style = MaterialTheme.typography.titleSmall)
      devices()
    }
  }
}

/** The account's two parts, with their state and dialogs; [layout] puts them on the screen. */
@Composable
private fun AccountContents(
  account: CocoAccount,
  user: AuthUser,
  onSignOut: suspend (remove: Boolean) -> Unit,
  what: String? = null,
  unsent: suspend () -> Boolean = { false },
  hasPassword: Boolean = true,
  layout: @Composable (details: @Composable ColumnScope.() -> Unit, devices: @Composable ColumnScope.() -> Unit) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var sessions by remember { mutableStateOf<List<AuthSession>?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  var devicesMessage by remember { mutableStateOf<String?>(null) }
  var changingPassword by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var askingWhat by remember { mutableStateOf(false) }
  var losingAll by remember { mutableStateOf(false) }

  fun signOut(remove: Boolean) {
    busy = true
    // Seen through even if the page is left meanwhile: half a sign-out would leave the phone half set up.
    scope.launch { try { withContext(NonCancellable) { onSignOut(remove) } } finally { busy = false } }
  }

  fun signOutUnlessLosing() {
    busy = true // finding out may take a moment
    scope.launch {
      val loses = try { unsent() } finally { busy = false }
      if (loses) losingAll = true else signOut(remove = true)
    }
  }

  suspend fun loadSessions() {
    runCatching { account.api.sessions() }
      .onSuccess { sessions = it.sortedByDescending { s -> s.lastUsedAt } }
      .onFailure { devicesMessage = AuthErrors.describe(it, "") }
  }
  LaunchedEffect(user.id) { loadSessions() }

  layout(
    {
      Text("Signed in as ${user.username.breakable()} (${user.kind})", style = MaterialTheme.typography.bodyLarge)
      if (hasPassword) SettingsNote(if (user.mfa) "Two-step verification is on." else "Two-step verification is off. Turn it on from the Coco account page on the web.")
      SettingsNote("Server: ${account.servers.authUrl}")
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasPassword) SecondaryButton(onClick = { changingPassword = true }) { Text("Change password") }
        SecondaryButton(enabled = !busy, onClick = { if (what != null) askingWhat = true else signOutUnlessLosing() }) { Text(if (busy) "Signing out…" else "Sign out") }
      }
      message?.let { SettingsNote(it) }
    },
    {
      val list = sessions
      if (list == null && devicesMessage == null) SettingsNote("Loading…")
      list?.forEachIndexed { i, s ->
        if (i > 0) HorizontalDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text((s.clientName ?: s.clientKind ?: "Unknown device") + if (s.current) " (this device)" else "")
            SettingsNote(
              listOfNotNull(
                s.app,
                s.lastUsedAt.takeIf { it > 0 }?.let { "Last used ${CocoTime.short(context, it)}" },
                s.createdAt.takeIf { it > 0 }?.let { "Signed in ${CocoTime.short(context, it)}" },
              ).joinToString("\n"),
            )
          }
          if (!s.current) TextButton(onClick = {
            scope.launch {
              runCatching { account.api.revokeSession(s.id) }
                .onSuccess { devicesMessage = "Signed out ${s.clientName ?: "that device"}"; loadSessions() }
                .onFailure { devicesMessage = AuthErrors.describe(it, "") }
            }
          }) { Text("Sign out") }
        }
      }
      devicesMessage?.let { SettingsNote(it) }
    },
  )

  val losing by produceState(false, askingWhat) { value = askingWhat && unsent() }
  if (askingWhat) KeepOrRemove(
    title = "Sign out?",
    text = "Your $what stop syncing with this phone. Keep the ones that are on it, or remove them from it? " + if (losing) UNSENT else "On the server nothing changes.",
    onDismiss = { askingWhat = false },
  ) { keep -> askingWhat = false; signOut(remove = !keep) }

  // An app that has nothing without an account: there is no keeping, only waiting until it is sent.
  if (losingAll) AlertDialog(
    onDismissRequest = { losingAll = false },
    title = { Text("Sign out?") },
    text = { Text("Some changes haven't reached the server yet: signing out loses them.") },
    confirmButton = { TextButton({ losingAll = false; signOut(remove = true) }) { Text("Sign out", color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton({ losingAll = false }) { Text("Cancel") } },
  )

  if (changingPassword) {
    ChangePasswordDialog(
      onDismiss = { changingPassword = false },
      onChange = { current, new ->
        account.api.changePassword(current, new)
        message = "Password changed. Your other devices were signed out."
        loadSessions()
      },
    )
  }
}

private const val UNSENT = "Some changes haven't reached the server yet: removing loses them."

/**
 * Asked when someone signs in while [what] ("birthdays") of another account, [owner]'s, are still on the phone. Until
 * it is answered nothing may be sent. [onCancel] signs out again and leaves everything as it was; [unsent] as in [CocoAccountScreen].
 */
@Composable
fun OtherAccountsData(what: String, owner: String, signedInAs: String, unsent: Boolean, onCancel: () -> Unit, onAnswer: (keep: Boolean) -> Unit) = KeepOrRemove(
  title = "Whose $what are these?",
  text = "The $what on this phone are from the account ${owner.breakable()}. Keep them and add them to ${signedInAs.breakable()}, or remove them from this phone?" + if (unsent) " $UNSENT" else "",
  onDismiss = onCancel,
  onAnswer = onAnswer,
)

@Composable
private fun KeepOrRemove(title: String, text: String, onDismiss: () -> Unit, onAnswer: (keep: Boolean) -> Unit) = AlertDialog(
  onDismissRequest = onDismiss,
  title = { Text(title) },
  text = { Text(text) },
  confirmButton = { TextButton({ onAnswer(true) }) { Text("Keep") } },
  dismissButton = {
    TextButton({ onAnswer(false) }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
    TextButton(onDismiss) { Text("Cancel") }
  },
)

/** Current password, new password twice. The server checks strength; the app checks length and the repeat. */
@Composable
fun ChangePasswordDialog(onDismiss: () -> Unit, onChange: suspend (current: String, new: String) -> Unit) {
  val scope = rememberCoroutineScope()
  var current by remember { mutableStateOf("") }
  var new by remember { mutableStateOf("") }
  var repeat by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  val pw = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Change password") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CocoTextField(current, { current = it }, label = { Text("Current password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = pw)
        CocoTextField(new, { new = it }, label = { Text("New password (12+ characters)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = pw)
        CocoTextField(repeat, { repeat = it }, label = { Text("New password again") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = pw)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      }
    },
    confirmButton = {
      TextButton(enabled = !busy, onClick = {
        error = PasswordRules.check(new, repeat)
        if (error != null) return@TextButton
        busy = true
        scope.launch {
          try {
            onChange(current, new)
            onDismiss()
          } catch (e: Exception) {
            error = if ((e as? app.coco.core.network.ApiException)?.code == "invalid_credentials") "The current password is wrong."
            else AuthErrors.describe(e, "")
          } finally {
            busy = false
          }
        }
      }) { Text("Change") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

/** What the app checks before sending a new password (the server applies the full rules). */
object PasswordRules {
  const val MIN_LENGTH = 12
  const val MAX_LENGTH = 256

  fun check(new: String, repeat: String): String? = when {
    new.length < MIN_LENGTH -> "Use at least $MIN_LENGTH characters."
    new.length > MAX_LENGTH -> "Use at most $MAX_LENGTH characters."
    new != repeat -> "The two new passwords don't match."
    else -> null
  }
}

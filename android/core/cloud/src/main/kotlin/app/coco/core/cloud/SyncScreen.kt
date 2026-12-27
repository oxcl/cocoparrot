package app.coco.core.cloud

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/**
 * "Sync" in an app's settings, in place of [CocoAccountRow] while nobody is signed in. [what] is what would be synced:
 * "your birthdays".
 */
@Composable
fun SyncRow(account: CocoAccount, what: String, onSetUp: () -> Unit, onAccount: () -> Unit) {
  val state by account.state.collectAsStateWithLifecycle()
  val ended = when (val s = state) {
    is AccountState.SignedIn -> return CocoAccountRow(account, onAccount)
    is AccountState.SignedOut -> s.ended
  }
  PaddedCard(onClick = onSetUp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Column(Modifier.weight(1f)) {
        Text("Sync", style = MaterialTheme.typography.bodyLarge)
        SettingsNote(if (ended != null) "Stopped: ${ended.user.username} was signed out. Everything is still on this phone." else "Off. Have $what on your other phones and in the browser.")
      }
      Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/**
 * Turning on sync: a server on the person's own Cloudflare account, or signing in to one they have. [onDone] is called
 * once signed in; [afterSignIn] is the app's own part of signing in. [title] and [why] are for an app
 * whose server is more than sync, or may cost something: [why] says so.
 */
@Composable
fun SyncScreen(
  account: CocoAccount,
  appName: String,
  what: String,
  sync: CloudSync,
  onBack: () -> Unit,
  onDone: () -> Unit,
  afterSignIn: suspend (AuthUser) -> Unit = {},
  title: String = "Sync",
  why: String? = null,
) {
  val state by sync.state.collectAsStateWithLifecycle()
  val signedIn by account.state.collectAsStateWithLifecycle()
  var haveOne by rememberSaveable { mutableStateOf(false) }
  BackHandler(haveOne) { haveOne = false }
  if (haveOne) return CocoSignInScreen(account, appName, onSignedIn = { onDone() }, onBack = { haveOne = false }, afterSignIn = afterSignIn)
  // Somebody signed in is here to let the app look after the server they have.
  LaunchedEffect(signedIn, state.busy, state.access) { if (signedIn is AccountState.SignedIn && !state.busy && state.access != null) onDone() }

  FormScaffold(title, onBack) {
    when {
      state.busy -> Working(state.step!!)
      state.byHand != null -> TakeOver(state.byHand!!, state.error, sync::takeOver, sync::dismiss)
      state.choices.isNotEmpty() -> ChooseAccount(state.choices, sync::choose)
      else -> Start(what, why, sync.tokenPage, state.error, onConnect = { sync.connect(it, afterSignIn) }, onHaveOne = { sync.dismiss(); haveOne = true }.takeIf { signedIn !is AccountState.SignedIn })
    }
  }
}

@Composable
private fun Working(step: String) {
  PaddedCard {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
      Text(step, style = MaterialTheme.typography.bodyLarge)
    }
  }
  SettingsNote("This takes about half a minute. You can leave this page meanwhile.")
}

@Composable
private fun ChooseAccount(accounts: List<CloudflareAccount>, onChoose: (CloudflareAccount) -> Unit) {
  var chosen by remember { mutableStateOf(accounts.first()) }
  Text("Which Cloudflare account?", style = MaterialTheme.typography.titleMedium)
  accounts.forEach { ChoiceCard(it.name, "", selected = it == chosen, onClick = { chosen = it }) }
  PrimaryButton({ onChoose(chosen) }, Modifier.fillMaxWidth()) { Text("Set up here") }
}

/** A Coco server that was set up by hand, found on [on]: nothing on it is replaced but the program. */
@Composable
fun TakeOver(on: CloudflareAccount, error: String?, onTakeOver: () -> Unit, onCancel: () -> Unit) {
  Text("You have a Coco server", style = MaterialTheme.typography.titleMedium)
  Text("There is one on your Cloudflare account ${on.name} that was set up by hand. The app can take it over and keep it up to date from now on.", style = MaterialTheme.typography.bodyLarge)
  Text(
    "Everything on it stays: your data, its address, your password and who is signed in. If the update fails, the database is put back as it was.",
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  error?.let { SettingsNote(it, error = true) }
  PrimaryButton(onTakeOver, Modifier.fillMaxWidth()) { Text("Take it over") }
  TextButton(onCancel) { Text("Leave it as it is") }
}

@Composable
private fun ColumnScope.Start(what: String, why: String?, tokenPage: String, error: String?, onConnect: (String) -> Unit, onHaveOne: (() -> Unit)?) {
  val context = LocalContext.current
  var token by remember { mutableStateOf("") } // a secret: never saved into instance state
  var noBrowser by remember { mutableStateOf(false) }
  Text(why ?: "Have $what on your other phones and in the browser. They go to a server of your own.", style = MaterialTheme.typography.bodyLarge)
  Text(
    "The app sets the server up on your Cloudflare account${if (why == null) ", and a free one is enough" else ""}. The makers of this app can't see it.",
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  SettingsSection("1. Let the app in") {
    Text("Sign in at Cloudflare. At the bottom of the page tap Continue to summary, then Create Token, and copy it. Everything is filled in already.")
    SecondaryButton({
      try {
        context.startActivity(Intent(Intent.ACTION_VIEW, tokenPage.toUri()))
      } catch (_: ActivityNotFoundException) {
        noBrowser = true
      }
    }) { Text("Open Cloudflare") }
    if (noBrowser) SettingsNote("This phone has no browser.", error = true)
  }
  SettingsSection("2. Paste the token") {
    CocoTextField(
      token, { token = it.trim() }, Modifier.fillMaxWidth(),
      label = { Text("Token") }, singleLine = true,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { if (token.isNotEmpty()) onConnect(token) }),
      trailingIcon = {
        IconButton({
          val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
          clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.let { token = it.toString().trim() }
        }) { Icon(Icons.Outlined.ContentPaste, "Paste") }
      },
    )
    error?.let { SettingsNote(it, error = true) }
    PrimaryButton({ onConnect(token) }, Modifier.fillMaxWidth(), enabled = token.isNotEmpty()) { Text("Set up") }
  }
  onHaveOne?.let { TextButton(it) { Text("I have a server already") } }
}

/** For CocoAccountScreen's `ownServer`: null when the app didn't set up the server itself. */
@Composable
fun ownServer(sync: CloudSync?): (@Composable ColumnScope.() -> Unit)? {
  if (sync == null) return null
  val state by sync.state.collectAsStateWithLifecycle()
  val access = state.access ?: return null
  return {
    Text("On your Cloudflare account ${access.accountName}")
    when {
      state.busy -> SettingsNote("${state.step}…")
      state.outdated -> {
        SettingsNote("Your server is older than this app.")
        PrimaryButton(sync::update) { Text("Update your server") }
      }
      else -> SettingsNote("Up to date with this app.")
    }
    state.error?.let { SettingsNote(it, error = true) }
    SwitchRow("Update by itself", access.updatesItself, { sync.setUpdatesItself(it) })
  }
}

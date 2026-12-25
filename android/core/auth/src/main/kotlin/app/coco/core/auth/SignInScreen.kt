package app.coco.core.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.BrandName
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton

/**
 * The one sign-in screen of every Coco app: one tap when another Coco app on this phone is signed in, else a Coco account's username and password, then a 6-digit code (or a
 * recovery code) when the account has two-step verification. The "Server" row says which servers it signs in to and opens
 * [ServerForm] to change them; a build without servers of its own starts there.
 *
 * [afterSignIn] runs product setup before the screen reports success; [onSignedIn] is called once everything is done.
 */
@Composable
fun CocoSignInScreen(
  account: CocoAccount,
  appName: String,
  onSignedIn: (AuthUser) -> Unit,
  modifier: Modifier = Modifier,
  intro: String? = null,
  onBack: (() -> Unit)? = null,
  afterSignIn: suspend (AuthUser) -> Unit = {},
) {
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val controller = remember(account) { SignInController(account, scope, appName, PhoneApps(context.applicationContext), afterSignIn) }
  val state by controller.state.collectAsStateWithLifecycle()
  var username by rememberSaveable { mutableStateOf(account.user?.username.orEmpty()) }
  var password by remember { mutableStateOf("") } // never saved into instance state
  var code by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var servers by remember { mutableStateOf(account.servers) }
  var editingServers by rememberSaveable { mutableStateOf(!servers.isComplete) }
  var otherAccount by rememberSaveable { mutableStateOf(false) }
  val autofill = LocalAutofillManager.current

  LaunchedEffect(state.step) {
    if (state.step == SignInController.Step.Done) {
      password = ""
      autofill?.commit() // lets the password manager offer to save the credentials
      state.user?.let(onSignedIn)
    }
  }

  LaunchedEffect(controller, servers) { controller.findPhoneAccounts() }

  Column(
    modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (onBack != null) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
    } else {
      Spacer(Modifier.height(32.dp))
    }
    BrandName(Modifier.padding(bottom = 4.dp), appName, icon = 36.dp, style = MaterialTheme.typography.headlineMedium)
    if (editingServers) {
      ServerForm(
        account,
        appName,
        onSaved = { servers = it; editingServers = false },
        onCancel = if (servers.isComplete) ({ editingServers = false }) else null,
      )
      return@Column
    }
    Text("Sign in with your Coco account", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

    when (state.step) {
      SignInController.Step.Code -> {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Text("Two-step verification", style = MaterialTheme.typography.titleMedium)
        Text(
          if ("recovery" in state.methods) "Enter the 6-digit code from your authenticator app, or one of your recovery codes."
          else "Enter the 6-digit code from your authenticator app.",
          style = MaterialTheme.typography.bodyMedium,
        )
        CocoTextField(
          value = code,
          onValueChange = { v -> code = v.filter { it.isLetterOrDigit() || it == '-' }.take(32) },
          label = { Text("Code") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentType = ContentType.SmsOtpCode },
          keyboardOptions = KeyboardOptions(
            // digits for TOTP; recovery codes have letters, so a full keyboard when they're allowed
            keyboardType = if ("recovery" in state.methods) KeyboardType.Ascii else KeyboardType.NumberPassword,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
          ),
          keyboardActions = KeyboardActions(onDone = { controller.submitCode(code) }),
        )
        Error(state.error)
        PrimaryButton(onClick = { controller.submitCode(code) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
          if (state.busy) Busy() else Text("Verify")
        }
        TextButton(onClick = { code = ""; controller.backToCredentials() }) { Text("Use a different account") }
      }

      else -> if (state.looking) {
        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
      } else if (state.phoneAccounts.isNotEmpty() && !otherAccount) {
        PhoneAccounts(state, onContinue = controller::continueAs, onOther = { controller.dismissError(); otherAccount = true })
      } else {
        ServerRow(servers, onClick = { editingServers = true })
        CocoTextField(
          value = username,
          onValueChange = { username = it.trim() },
          label = { Text("Username") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
          // no auto-capitalisation / autocorrect: they silently change what you typed
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
          ),
        )
        CocoTextField(
          value = password,
          onValueChange = { password = it },
          label = { Text("Password") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
          visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
          ),
          keyboardActions = KeyboardActions(onDone = { controller.signIn(username, password) }),
          trailingIcon = {
            IconButton(onClick = { showPassword = !showPassword }) {
              Icon(if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (showPassword) "Hide password" else "Show password")
            }
          },
        )
        Error(state.error)
        PrimaryButton(onClick = { controller.signIn(username, password) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
          if (state.busy) Busy() else Text("Sign in")
        }
        if (state.phoneAccounts.isNotEmpty()) {
          TextButton(onClick = { controller.dismissError(); otherAccount = false }) { Text("Back to the account on this phone") }
        }
      }
    }
  }
}

/** The accounts other Coco apps on this phone use: one to continue with, or a choice when they differ. */
@Composable
internal fun PhoneAccounts(state: SignInController.State, onContinue: (PhoneAccount) -> Unit, onOther: () -> Unit) {
  val accounts = state.phoneAccounts
  var chosenName by rememberSaveable { mutableStateOf<String?>(null) }
  val chosen = accounts.find { it.username == chosenName } ?: accounts.first()
  if (accounts.size == 1) {
    PaddedCard {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CocoAvatar(chosen.username)
        Column(Modifier.weight(1f)) {
          Text(chosen.username, style = MaterialTheme.typography.titleMedium)
          Text("Signed in to ${chosen.appName} on this phone", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  } else {
    accounts.forEach { a ->
      ChoiceCard(a.username, "Signed in to ${a.appName} on this phone", selected = a == chosen, onClick = { chosenName = a.username })
    }
  }
  Error(state.error)
  PrimaryButton(onClick = { onContinue(chosen) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
    if (state.busy) Busy() else Text("Continue as ${chosen.username}")
  }
  TextButton(onClick = onOther, enabled = !state.busy) { Text("Use a different account") }
}

@Composable
private fun Error(text: String?) {
  text?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun Busy() = CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)

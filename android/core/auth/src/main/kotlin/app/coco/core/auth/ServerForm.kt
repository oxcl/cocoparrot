package app.coco.core.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.PrimaryButton
import kotlinx.coroutines.launch

/** Which servers the app signs in to, in full; tapping it opens [ServerForm]. */
@Composable
internal fun ServerRow(servers: ServerUrls, onClick: () -> Unit) {
  CocoCard(onClick = onClick) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Outlined.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Server", style = MaterialTheme.typography.titleSmall)
        Text(shown(servers.serverUrl), style = MaterialTheme.typography.bodyMedium)
        Text("Coco account: ${shown(servers.authUrl)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
  }
}

/** With a place to break after each dot, so that a long address wraps between its parts and not inside a word. */
private fun shown(url: String) = url.removePrefix("https://").replace(".", ".\u200B")

/**
 * The two servers of an app: Coco Auth and the product's own. They are kept once [ServerCheck] found both; otherwise each
 * field says what is wrong with it. [onCancel] is null when there is nothing to go back to (no servers yet).
 */
@Composable
internal fun ServerForm(account: CocoAccount, appName: String, onSaved: (ServerUrls) -> Unit, onCancel: (() -> Unit)?) {
  val scope = rememberCoroutineScope()
  val check = remember(account) { ServerCheck(account.allowLocalHttp) }
  DisposableEffect(check) { onDispose { check.close() } }
  var auth by rememberSaveable { mutableStateOf(account.servers.authUrl) }
  var server by rememberSaveable { mutableStateOf(account.servers.serverUrl) }
  var result by remember { mutableStateOf(ServerCheck.Result()) }
  var busy by remember { mutableStateOf(false) }

  fun save() {
    if (busy) return
    busy = true
    scope.launch {
      try {
        result = check.check(auth, server)
        result.servers?.let {
          account.servers = it
          onSaved(account.servers)
        }
      } finally {
        busy = false
      }
    }
  }

  Text("Your server", style = MaterialTheme.typography.titleLarge)
  Text(
    "$appName works with a server that you or someone you trust runs on Cloudflare. It has two addresses: one for the Coco " +
      "account you sign in with, and one for $appName itself.",
    style = MaterialTheme.typography.bodyMedium,
  )
  UrlField(auth, { auth = it; result = result.copy(authError = null) }, "Coco account server", "auth.example.com", result.authError, ImeAction.Next) {}
  UrlField(server, { server = it; result = result.copy(serverError = null) }, "$appName server", "app.example.com", result.serverError, ImeAction.Done) { save() }
  PrimaryButton(onClick = ::save, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
    if (busy) Busy() else Text("Use this server")
  }
  val defaults = account.defaultServers
  if (defaults.isComplete && (auth != defaults.authUrl || server != defaults.serverUrl)) {
    TextButton(onClick = { auth = defaults.authUrl; server = defaults.serverUrl; result = ServerCheck.Result() }) { Text("Fill in the usual server") }
  }
  if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancel") }
}

@Composable
private fun UrlField(value: String, onChange: (String) -> Unit, label: String, example: String, error: String?, ime: ImeAction, onDone: () -> Unit) {
  CocoTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    placeholder = { Text(example) },
    supportingText = error?.let { { Text(it) } },
    isError = error != null,
    singleLine = true,
    modifier = Modifier.fillMaxWidth(),
    keyboardOptions = KeyboardOptions(
      keyboardType = KeyboardType.Uri,
      autoCorrectEnabled = false,
      capitalization = KeyboardCapitalization.None,
      imeAction = ime,
    ),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
  )
}

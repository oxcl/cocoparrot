package app.coco.jobs.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.jobs.data.WebsiteHook
import app.coco.jobs.data.failure
import kotlinx.coroutines.launch

/** Where the public part of the profile is sent when it changes, the secret the website checks it with, and how the last try went. */
@Composable
fun WebsiteHookScreen(onBack: () -> Unit) {
  val control = LocalServer.current.control
  var hook by remember { mutableStateOf<WebsiteHook?>(null) }
  val error = rememberLoading(Unit) { hook = control.websiteHook() }
  FormScaffold("Your website", onBack) {
    Hint("Your website is sent your resumes whenever they change. Each application that is ready or sent has a page too, which only who has its address finds. With it goes the company, the job's title and when you applied, for you alone: no page shows them. Each page shows its own email address; your phone, material and notes on jobs are never sent.")
    error?.let { Offline(it) }
    val now = hook ?: return@FormScaffold run { if (error == null) Hint("Loading…") }
    HookForm(now) { hook = it }
  }
}

@Composable
private fun HookForm(now: WebsiteHook, onChange: (WebsiteHook) -> Unit) {
  val context = LocalContext.current
  val control = LocalServer.current.control
  val scope = rememberCoroutineScope()
  var url by rememberSaveable { mutableStateOf(now.url) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun run(failed: String, block: suspend () -> WebsiteHook) {
    busy = true
    error = null
    scope.launch {
      error = failure { onChange(block()) }?.let { "$failed: $it" }
      busy = false
    }
  }

  PaddedCard { Line(url, { url = it }, "Where to send it", hint = "The developer of the website gives you this address. Leave it empty to stop.", keyboard = KeyboardType.Uri) }
  error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
  PrimaryButton(enabled = !busy && url.trim() != now.url, modifier = Modifier.fillMaxWidth(), onClick = {
    val clean = if (url.isBlank()) "" else webAddress(url)
    if (clean == null) error = "That isn't a web address"
    else run("Not saved") { control.saveWebsiteHook(clean).also { url = it.url } }
  }) { Text("Save the address") }
  if (now.url.isEmpty()) return

  Text(hookState(now, use24Hour()))
  SecondaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { run("Not sent") { control.sendToWebsite() } }) { Text(if (busy) "One moment…" else "Send now") }
  SectionHeading("For the developer")
  Hint("The website checks with this secret that what arrives comes from you. Give it only to the website.")
  ToCopy("The secret", now.secret) { copySecret(context, it) }
}

fun hookState(hook: WebsiteHook, use24Hour: Boolean): String = when {
  hook.problem.isNotEmpty() -> "Not sent: ${hook.problem}. It is tried again every 10 minutes."
  hook.sentAt != null -> "Sent ${momentText(hook.sentAt, use24Hour)}. The website is up to date."
  else -> "Not sent yet. It goes out within 10 minutes."
}

package app.coco.cloud.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.CloudApp
import app.coco.cloud.cloudflare.ActivityBrowser
import app.coco.cloud.cloudflare.CloudBrowser
import app.coco.cloud.CloudBrand
import app.coco.cloud.server.CloudflareAccount
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.cloud.Working
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.launch

/** What an app is called on this phone. */
@Composable
fun appLabel(packageName: String): String {
  val packages = LocalContext.current.packageManager
  return remember(packageName) { runCatching { packages.getApplicationInfo(packageName, 0).loadLabel(packages).toString() }.getOrDefault(packageName) }
}

fun openApp(context: Context, packageName: String) {
  context.packageManager.getLaunchIntentForPackage(packageName)?.let(context::startActivity)
}

@Composable
fun cloudBrowser(): CloudBrowser {
  val activity = checkNotNull(LocalActivity.current) { "Not in an activity" }
  return remember(activity) { ActivityBrowser(activity) }
}

/** The pages of signing in to Cloudflare, setting up the server and choosing AI, while there is one to show; else [otherwise]. */
@Composable
fun CloudSteps(app: CloudApp, otherwise: @Composable () -> Unit) {
  val cloudflare = app.cloudflare
  val state by cloudflare.state.collectAsStateWithLifecycle()
  val server by app.server.state.collectAsStateWithLifecycle()
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val step = server.step
  when {
    state.signingIn -> {
      BackHandler(onBack = cloudflare::stopWaiting)
      FormScaffold("Cloudflare", cloudflare::stopWaiting) { Working("Waiting for you at Cloudflare", cloudflare::stopWaiting) }
    }
    state.choices.isNotEmpty() -> {
      val scope = rememberCoroutineScope()
      val back: () -> Unit = { scope.launch { cloudflare.signOut() } }
      BackHandler(onBack = back)
      FormScaffold("Cloudflare", back) { ChooseAccount(state.choices, cloudflare::use) }
    }
    server.asksAi -> FirstAi(app, onDone = app.server::aiIsAnswered)
    // An update goes on beside everything else, and the page about the server tells of it.
    step != null && account is AccountState.SignedOut -> FormScaffold("Your server", null) {
      Working(step)
      SettingsNote("This takes about a minute, and only once.")
    }
    else -> otherwise()
  }
}

@Composable
private fun ChooseAccount(accounts: List<CloudflareAccount>, onChoose: (CloudflareAccount) -> Unit) {
  var chosen by remember { mutableStateOf(accounts.first()) }
  Text("Which Cloudflare account?", style = MaterialTheme.typography.titleMedium)
  SettingsNote("Your server is set up on this one, for all Coco apps.")
  accounts.forEach { ChoiceCard(it.name, "", selected = it == chosen, onClick = { chosen = it }) }
  PrimaryButton({ onChoose(chosen) }, Modifier.fillMaxWidth()) { Text("Use this one") }
}

/** An app wants a server and there is none here yet. Afterwards it comes to the front again and goes on by itself. */
@Composable
fun AskPage(app: CloudApp, packageName: String) {
  val cloudflare = app.cloudflare
  val state by cloudflare.state.collectAsStateWithLifecycle()
  val server by app.server.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val browser = cloudBrowser()
  var haveOne by rememberSaveable { mutableStateOf(false) }
  val back: () -> Unit = {
    if (haveOne) haveOne = false
    else {
      cloudflare.notNow()
      openApp(context, packageName)
    }
  }
  BackHandler(onBack = back)
  if (haveOne) return CocoSignInScreen(CocoAuth.account, CloudBrand.appName, onSignedIn = { app.server.check(); scope.launch { cloudflare.letGoOn() } }, onBack = back)
  FormScaffold("A server for your Coco apps", back) {
    Text("${appLabel(packageName)} and your other Coco apps share one server, on your own Cloudflare account. Sign in once, and it is set up for all of them.", style = MaterialTheme.typography.bodyLarge)
    Text("The makers of these apps can't see what is on it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    (state.error ?: server.error)?.let { SettingsNote(it, error = true) }
    if (state.account == null) {
      PrimaryButton({ cloudflare.signIn(browser) }, Modifier.fillMaxWidth()) { Text("Sign in with Cloudflare") }
      SettingsNote("No account there yet? You can make one on the same page. A free one is enough.")
    } else PrimaryButton(cloudflare::goOn, Modifier.fillMaxWidth()) { Text("Set up your server") }
    TextButton({ haveOne = true }) { Text("I have a server already") }
    TextButton(back) { Text("Not now") }
  }
}

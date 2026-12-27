package app.coco.coco.ui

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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.coco.HubApp
import app.coco.coco.cloud.ActivityBrowser
import app.coco.coco.cloud.CloudBrowser
import app.coco.coco.cloud.Cloudflare
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CloudflareAccount
import app.coco.core.cloud.TakeOver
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

/** The pages of signing in to Cloudflare and setting up Coco's own server, while there is one to show; else [otherwise]. */
@Composable
fun CloudSteps(cloudflare: Cloudflare, sync: CloudSync, otherwise: @Composable () -> Unit) {
  val state by cloudflare.state.collectAsStateWithLifecycle()
  val own by sync.state.collectAsStateWithLifecycle()
  val byHand = own.byHand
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
    byHand != null && !own.busy -> {
      BackHandler(onBack = sync::dismiss)
      FormScaffold("Cloudflare", sync::dismiss) { TakeOver(byHand, own.error, sync::takeOver, sync::dismiss) }
    }
    own.busy -> FormScaffold("Cloudflare", null) { Working(own.step!!) }
    else -> otherwise()
  }
}

@Composable
private fun ChooseAccount(accounts: List<CloudflareAccount>, onChoose: (CloudflareAccount) -> Unit) {
  var chosen by remember { mutableStateOf(accounts.first()) }
  Text("Which Cloudflare account?", style = MaterialTheme.typography.titleMedium)
  SettingsNote("All Coco apps on this phone work on this one.")
  accounts.forEach { ChoiceCard(it.name, "", selected = it == chosen, onClick = { chosen = it }) }
  PrimaryButton({ onChoose(chosen) }, Modifier.fillMaxWidth()) { Text("Use this one") }
}

/** An app wants to sync. Once it is let in, it comes to the front again and goes on by itself. */
@Composable
fun AskPage(app: HubApp, packageName: String) {
  val cloudflare = app.cloudflare
  val state by cloudflare.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val browser = cloudBrowser()
  val name = appLabel(packageName)
  val back: () -> Unit = {
    cloudflare.notNow()
    openApp(context, packageName)
  }
  BackHandler(onBack = back)
  FormScaffold("Sync $name?", back) {
    val account = state.account
    Text(
      if (account == null) "$name gets a server of its own on your Cloudflare account. Sign in once, for all Coco apps on this phone."
      else "$name gets a server of its own on your Cloudflare account ${account.name}, and keeps it up to date.",
      style = MaterialTheme.typography.bodyLarge,
    )
    Text("The makers of these apps can't see what is on it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    state.error?.let { SettingsNote(it, error = true) }
    if (account == null) {
      PrimaryButton({ cloudflare.signIn(browser, packageName) }, Modifier.fillMaxWidth()) { Text("Sign in with Cloudflare") }
      SettingsNote("No account there yet? You can make one on the same page. A free one is enough.")
    } else {
      PrimaryButton({ cloudflare.letIn(packageName) }, Modifier.fillMaxWidth()) { Text("Sync $name") }
    }
    TextButton(back) { Text("Not now") }
  }
}

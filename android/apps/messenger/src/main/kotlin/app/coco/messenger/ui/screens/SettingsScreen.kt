package app.coco.messenger.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.TranslationSettingsSection
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.CloudRow
import app.coco.core.cloud.CloudSync as SharedCloud
import app.coco.core.onboarding.rememberAccess
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow
import app.coco.core.update.AboutSection
import app.coco.messenger.BuildConfig
import app.coco.messenger.MessengerBrand
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.ui.FilteringSpam
import app.coco.messenger.ui.ForSims
import kotlinx.coroutines.delay

/** Shared settings scaffold (core:ui) with this phone's sync status and the row that opens the page of the account and sync (core:onboarding). */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAccount: () -> Unit, onSetUp: () -> Unit) {
  val context = LocalContext.current
  val config = remember { CloudConfig(context) }
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  var tick by remember { mutableIntStateOf(0) } // re-read status
  var message by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) {
    while (true) {
      delay(2_000)
      tick++
    }
  }

  SettingsScaffold(onBack = onBack) {
    @Suppress("UNUSED_EXPRESSION") tick
    SpamSection(config, registered, onSetUp)
    if (registered) {
      TranslationSettingsSection(Cloud.translation)
      SettingsSection("This phone") {
        val own = SimLines.own(context)
        SettingsNote(
          if (own.isEmpty()) "Lines: registering…"
          else "Lines: " + own.joinToString { if (it.subId >= 0) "SIM (sub ${it.subId})" else "SMS" },
        )
        val tellApart = rememberAccess(ForSims) { CloudSync.registerLines(context) }
        if (!ForSims.granted(context)) SecondaryButton(onClick = tellApart) { Text("Tell SIM cards apart") }
        Text(if (config.lastSyncAt > 0) "Last upload: ${formatTime(context, config.lastSyncAt)}" else "Uploading message history…")
        config.lastError?.let { SettingsNote("Last error: $it", error = true) }
        SecondaryButton(onClick = {
          CloudSync.registerLines(context)
          CloudSync.checkOutbox(context)
          CloudSync.pullChanges(context)
          message = "Sync started"
        }) { Text("Sync now") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
      }
    }
    CloudRow(CocoAuth.account, onOpen = onAccount)
    AboutSection(MessengerBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** On as soon as there is a server whose AI decides; before that the switch introduces it. */
@Composable
private fun SpamSection(config: CloudConfig, registered: Boolean, onSetUp: () -> Unit) {
  val cloud = SharedCloud.sharedOrNull?.state?.collectAsStateWithLifecycle()?.value
  var wanted by remember { mutableStateOf(config.spamFilter) }
  fun want(on: Boolean) {
    config.spamFilter = on
    wanted = on
  }
  val turnOn = rememberFeature(FilteringSpam, onSetUp) { want(true) }
  val on = wanted && registered && cloud?.ai?.decide != AiChoice.Off
  SettingsSection("Spam") {
    SwitchRow("Spam filter", on, { if (it) turnOn() else want(false) }, note = "Checks texts from numbers you don't know. Spam goes to Spam without a sound.")
  }
}

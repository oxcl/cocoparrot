package app.coco.messenger.ui.screens

import androidx.compose.material3.AlertDialog
import app.coco.core.ui.PaddedCard
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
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
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.update.AboutSection
import app.coco.core.ui.NotificationSettingsSection
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.messenger.BuildConfig
import app.coco.messenger.MessengerBrand
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import kotlinx.coroutines.delay

/** What the choice of notifications is about here, in the question after signing in and in Settings. */
const val NOTIFICATIONS_ABOUT = "Texts that arrive on this phone always notify you. This is about the rest: " +
  "texts on your other phones, and texts you send from the web through this phone."

/** Shared settings scaffold (core:ui) with this phone's sync status and the row that opens the Coco account's page (core:auth). */
@Composable
fun SettingsScreen(onBack: () -> Unit, onSignIn: () -> Unit, onAccount: () -> Unit) {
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
    if (registered) {
      NotificationSettingsSection(NOTIFICATIONS_ABOUT)
      TranslationSettingsSection(Cloud.translation)
      SettingsSection("This phone") {
        val own = SimLines.own(context)
        SettingsNote(
          if (own.isEmpty()) "Lines: registering…"
          else "Lines: " + own.joinToString { if (it.subId >= 0) "SIM (sub ${it.subId})" else "SMS" } +
            if (SimLines.discover(context).isEmpty()) " · allow \"Phone\" permission to tell SIMs apart" else "",
        )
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
      CocoAccountRow(CocoAuth.account, onClick = onAccount)
    } else {
      PaddedCard(onClick = onSignIn) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Sync", style = MaterialTheme.typography.bodyLarge)
            SettingsNote("Off. Everything stays on this phone.")
          }
          Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
    AboutSection(MessengerBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** Another account signs in than the one this phone belonged to: does what was done here go along? */
@Composable
fun BringAlongDialog(onAnswer: (Boolean) -> Unit) = AlertDialog(
  onDismissRequest = {},
  title = { Text("Take these along?") },
  text = { Text("The stars, pins, archive and drafts on this phone are from another account. They can move to this one, or be removed. Your messages stay on the phone either way.") },
  confirmButton = { PrimaryButton(onClick = { onAnswer(true) }) { Text("Take along") } },
  dismissButton = { SecondaryButton(onClick = { onAnswer(false) }) { Text("Remove") } },
)

package app.coco.core.handover

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.common.CocoApps
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.Tones

/** Opens Coco Cloud, if it is on this phone. */
fun openCloud(context: Context) {
  val cloudApp = AppLink.find(context, AppLink.CLOUD).firstOrNull() ?: return
  context.packageManager.getLaunchIntentForPackage(cloudApp.packageName)?.let { context.startActivity(it) }
}

/** Shown while Coco Cloud can't ring for this app. */
@Composable
fun CloudBanner(modifier: Modifier = Modifier) {
  val state by CloudReminders.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val open = { openCloud(context) }
  when (state) {
    CloudAppState.UNKNOWN, CloudAppState.READY -> Unit
    CloudAppState.MISSING -> NoticeCard(
      "Reminders won't ring", modifier, text = "Coco Cloud rings them for all Coco apps. Install it on this phone, or update it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Get Coco Cloud", onAction = { CocoApps.getCloud(context) },
    )
    CloudAppState.SILENT -> NoticeCard(
      "Reminders may be out of date", modifier, text = "Coco Cloud rings them, and it doesn't answer. Open it once.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Open Coco Cloud", onAction = open,
    )
    CloudAppState.SETUP -> NoticeCard(
      "Alarms may not ring", modifier, text = "Coco Cloud rings them, and your phone has settings to change for it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Set it up in Coco Cloud", onAction = open,
    )
  }
}

/** "Reminders" of a settings screen: [text] says what this app is reminded of, and Coco Cloud has the rest. */
@Composable
fun ReminderSettings(text: String) {
  val state by CloudReminders.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  CloudBanner()
  SettingsNote(text)
  if (state != CloudAppState.MISSING) SecondaryButton(onClick = { openCloud(context) }) { Text("Open Coco Cloud") }
}

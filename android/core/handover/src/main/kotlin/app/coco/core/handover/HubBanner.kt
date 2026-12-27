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

/** Opens Coco Hub, if it is on this phone. */
fun openHub(context: Context) {
  val hub = AppLink.find(context, AppLink.HUB).firstOrNull() ?: return
  context.packageManager.getLaunchIntentForPackage(hub.packageName)?.let { context.startActivity(it) }
}

/** Shown while Coco Hub can't ring for this app. */
@Composable
fun HubBanner(modifier: Modifier = Modifier) {
  val state by HubReminders.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val open = { openHub(context) }
  when (state) {
    HubState.UNKNOWN, HubState.READY -> Unit
    HubState.MISSING -> NoticeCard(
      "Reminders won't ring", modifier, text = "Coco Hub rings them for all Coco apps. Install it on this phone, or update it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Get Coco Hub", onAction = { CocoApps.getHub(context) },
    )
    HubState.SILENT -> NoticeCard(
      "Reminders may be out of date", modifier, text = "Coco Hub rings them, and it doesn't answer. Open it once.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Open Coco Hub", onAction = open,
    )
    HubState.SETUP -> NoticeCard(
      "Alarms may not ring", modifier, text = "Coco Hub rings them, and your phone has settings to change for it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Set it up in Coco Hub", onAction = open,
    )
  }
}

/** "Reminders" of a settings screen: [text] says what this app is reminded of, and Coco Hub has the rest. */
@Composable
fun HubSettings(text: String) {
  val state by HubReminders.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  HubBanner()
  SettingsNote(text)
  if (state != HubState.MISSING) SecondaryButton(onClick = { openHub(context) }) { Text("Open Coco Hub") }
}

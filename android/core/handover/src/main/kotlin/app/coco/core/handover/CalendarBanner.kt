package app.coco.core.handover

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.Tones

/** Opens Coco Calendar, if it is on this phone. */
fun openCalendar(context: Context) {
  val calendar = AppLink.find(context, AppLink.CALENDAR).firstOrNull() ?: return
  context.packageManager.getLaunchIntentForPackage(calendar.packageName)?.let { context.startActivity(it) }
}

/** Shown while Coco Calendar can't ring for this app. [download]: where to get it, if this build knows. */
@Composable
fun CalendarBanner(modifier: Modifier = Modifier, download: String = "") {
  val state by CalendarReminders.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val open = { openCalendar(context) }
  when (state) {
    CalendarState.UNKNOWN, CalendarState.READY -> Unit
    CalendarState.MISSING -> NoticeCard(
      "Reminders won't ring", modifier, text = "Coco Calendar rings them. Install it on this phone, or update it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Get Coco Calendar".takeIf { download.isNotEmpty() },
      onAction = {
        try {
          context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(download)))
        } catch (_: ActivityNotFoundException) {
          // No browser on this phone.
        }
      },
    )
    CalendarState.SILENT -> NoticeCard(
      "Reminders may be out of date", modifier, text = "Coco Calendar rings them, and it doesn't answer. Open it once.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Open Coco Calendar", onAction = open,
    )
    CalendarState.SETUP -> NoticeCard(
      "Alarms may not ring", modifier, text = "Coco Calendar rings them, and your phone has settings to change for it.",
      tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Set it up in Calendar", onAction = open,
    )
  }
}

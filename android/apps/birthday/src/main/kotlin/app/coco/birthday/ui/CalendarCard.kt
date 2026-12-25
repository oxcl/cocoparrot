package app.coco.birthday.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.coco.birthday.BuildConfig
import app.coco.core.auth.PhoneAppState
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.Tones

/** Coco Calendar, which reminds of the dates. */
const val CALENDAR_APP = "com.cocoparrot.calendar"

/** Whether something keeps Coco Calendar on this phone from reminding. When it can't be told nothing is said. */
val PhoneAppState?.keepsQuiet get() = this == PhoneAppState.MISSING || this == PhoneAppState.NOT_SIGNED_IN

/** What to do so that Coco Calendar reminds on this phone; shown while [keepsQuiet]. */
@Composable
fun CalendarCard(state: PhoneAppState?, modifier: Modifier = Modifier) {
  if (!state.keepsQuiet) return
  val context = LocalContext.current
  val missing = state == PhoneAppState.MISSING
  NoticeCard(
    "You won't be reminded on this phone",
    modifier,
    text = if (missing) "Coco Calendar does the reminding. Install it and sign in with the same account." else "Coco Calendar does the reminding. Open it and sign in with the same account.",
    tone = Tones.Red,
    icon = Icons.Outlined.NotificationsNone,
    action = if (!missing) "Open Coco Calendar" else "Get Coco Calendar".takeIf { BuildConfig.CALENDAR_DOWNLOAD.isNotEmpty() },
    onAction = {
      val open = if (missing) Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.CALENDAR_DOWNLOAD)) else context.packageManager.getLaunchIntentForPackage(CALENDAR_APP)
      try {
        open?.let(context::startActivity)
      } catch (_: ActivityNotFoundException) {
        // No browser on this phone.
      }
    },
  )
}

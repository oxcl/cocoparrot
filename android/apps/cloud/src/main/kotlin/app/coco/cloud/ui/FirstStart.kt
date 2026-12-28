package app.coco.cloud.ui

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WorkOutline
import app.coco.core.alarm.AlarmPermissions
import app.coco.core.alarm.AlarmSetupActivity
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.cloud.CloudBrand

/** Android and the makers of phones have several switches for this, each on a page of its own: the guide goes through them. */
val ForAlarms = AppPermission(
  Icons.Outlined.Alarm, "Alarms on time", "So that reminders come to the minute, also while the phone sleeps, and loud ones open over the lock screen.",
  page = { Intent(it, AlarmSetupActivity::class.java) },
  granted = { AlarmPermissions.ready(it, loud = true) },
)

/** What Coco Cloud says and asks at its first start. Everything else is on its page, or asked for by the apps. */
val CloudOnboarding = Onboarding(
  appName = CloudBrand.appName,
  slides = listOf(
    Slide("One place for all Coco apps", "What they all need is here: their alarms, your notifications, your Cloudflare account and AI. You set it up once.") {
      SlidePicture(Icons.Outlined.Cloud, listOf(Icons.Outlined.Mail, Icons.Outlined.WorkOutline, Icons.Outlined.CalendarMonth), it)
    },
    Slide("Reminders you don't miss", "It rings for all of them, as a quiet notification or as loud as the alarm that wakes you. No account and no internet needed.") {
      SlidePicture(Icons.Outlined.NotificationsActive, listOf(Icons.Outlined.Alarm, Icons.Outlined.Schedule, Icons.Outlined.MoreTime), it)
    },
    Slide("Coco Cloud, on servers you own", "Your apps do more with it: other phones, the web, AI. Each app's server is on your account. Messages between them and this phone are encrypted for the app they are for.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.Cloud, Icons.Outlined.PhoneAndroid, Icons.Outlined.Notifications), it)
    },
  ),
  permissions = listOf(notificationPermission("Without them nothing can remind you."), ForAlarms),
)

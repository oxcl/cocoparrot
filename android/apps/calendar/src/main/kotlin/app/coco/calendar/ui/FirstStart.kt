package app.coco.calendar.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.core.app.NotificationManagerCompat
import app.coco.calendar.CalendarBrand
import app.coco.core.alarm.AlarmPermissions
import app.coco.core.alarm.AlarmSetupActivity
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture

/** Android asks for it from version 13 on; before, notifications are on unless the person turned them off in its settings. */
private val asksForNotifications = Build.VERSION.SDK_INT >= 33

private fun notificationSettings(context: Context) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

/** What Coco Calendar says and asks at its first start. */
val CalendarOnboarding = Onboarding(
  appName = CalendarBrand.appName,
  slides = listOf(
    Slide("See what kind of month it is", "Work, trips and birthdays show as small icons, so the days that matter stand out.") {
      SlidePicture(Icons.Outlined.CalendarMonth, listOf(Icons.Outlined.WorkOutline, Icons.Outlined.Flight, Icons.Outlined.Cake), it)
    },
    Slide("Reminders you don't miss", "A quiet notification, or an alarm as loud as the one that wakes you. You choose for each event.") {
      SlidePicture(Icons.Outlined.NotificationsActive, listOf(Icons.Outlined.Alarm, Icons.Outlined.Schedule, Icons.Outlined.MoreTime), it)
    },
    Slide("It all stays on your phone", "Your events are kept here and ring without internet. You don't need an account.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.WifiOff, Icons.Outlined.CalendarMonth, Icons.Outlined.Notifications), it)
    },
  ),
  permissions = listOf(
    AppPermission(
      Icons.Outlined.Notifications, "Notifications", "Without them nothing can remind you.",
      names = if (asksForNotifications) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
      page = if (asksForNotifications) null else ::notificationSettings,
      granted = { NotificationManagerCompat.from(it).areNotificationsEnabled() },
    ),
    // Android and the makers of phones have several switches for this, each on a page of its own: the guide goes through them.
    AppPermission(
      Icons.Outlined.Alarm, "Alarms on time", "So that reminders come to the minute, also while the phone sleeps, and loud ones open over the lock screen.",
      page = { Intent(it, AlarmSetupActivity::class.java) },
      granted = { AlarmPermissions.ready(it, loud = true) },
    ),
  ),
  syncs = "your events",
  notifications = "Your reminders ring from this phone whichever you choose. This only tells it at once when something changes on your other phones or the web.",
)

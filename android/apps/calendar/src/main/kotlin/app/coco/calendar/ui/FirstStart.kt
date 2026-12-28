package app.coco.calendar.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material.icons.outlined.WorkOutline
import app.coco.calendar.CalendarBrand
import app.coco.core.onboarding.ForReminders
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture

/** What Coco Calendar says and asks at its first start. Coco Cloud does the ringing. */
val CalendarOnboarding = Onboarding(
  appName = CalendarBrand.appName,
  slides = listOf(
    Slide("See what kind of month it is", "Work, trips and birthdays show as small icons, so the days that matter stand out.") {
      SlidePicture(Icons.Outlined.CalendarMonth, listOf(Icons.Outlined.WorkOutline, Icons.Outlined.Flight, Icons.Outlined.Cake), it)
    },
    Slide("Reminders you don't miss", "A quiet notification, or an alarm as loud as the one that wakes you. You choose for each event. Coco Cloud does the ringing, so have it on this phone too.") {
      SlidePicture(Icons.Outlined.NotificationsActive, listOf(Icons.Outlined.Alarm, Icons.Outlined.Schedule, Icons.Outlined.MoreTime), it)
    },
    Slide("It all stays on your phone", "Your events are kept here and ring without internet. You don't need an account.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.WifiOff, Icons.Outlined.CalendarMonth, Icons.Outlined.Notifications), it)
    },
  ),
  permissions = listOf(ForReminders),
  syncs = "your events",
  notifications = "Coco Cloud rings your reminders on this phone whichever you choose. This only tells it at once when something changes on your other phones or the web.",
)

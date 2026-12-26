package app.coco.push.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.WorkOutline
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.push.PushBrand

/** What Coco Push says and asks at its first start. Its server is set up on its home page: without one the app does nothing. */
val PushOnboarding = Onboarding(
  appName = PushBrand.appName,
  slides = listOf(
    Slide("One app for all notifications", "It receives for your other apps, so only one connection stays open and your battery lasts longer.") {
      SlidePicture(Icons.Outlined.Notifications, listOf(Icons.Outlined.Mail, Icons.Outlined.WorkOutline, Icons.Outlined.CalendarMonth), it)
    },
    Slide("Over a server of your own", "Messages are encrypted for the app they are for. The server only passes them on.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.Cloud, Icons.Outlined.PhoneAndroid, Icons.Outlined.Notifications), it)
    },
  ),
  permissions = listOf(notificationPermission("To show that it is connected, and to tell you when this phone was signed out.")),
)

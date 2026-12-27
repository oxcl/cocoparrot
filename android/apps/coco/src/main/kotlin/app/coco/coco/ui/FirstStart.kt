package app.coco.coco.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.WorkOutline
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.coco.HubBrand

/** What Coco says and asks at its first start. Everything else is on its page, or asked for by the apps. */
val HubOnboarding = Onboarding(
  appName = HubBrand.appName,
  slides = listOf(
    Slide("One place for all Coco apps", "What they all need is here: your Cloudflare account and your notifications. You set it up once.") {
      SlidePicture(Icons.Outlined.Hub, listOf(Icons.Outlined.Mail, Icons.Outlined.WorkOutline, Icons.Outlined.CalendarMonth), it)
    },
    Slide("Sync over servers of your own", "Each app's server is on your account. Messages between them and this phone are encrypted for the app they are for.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.Cloud, Icons.Outlined.PhoneAndroid, Icons.Outlined.Notifications), it)
    },
  ),
  permissions = listOf(notificationPermission("To show that it is connected, and to tell you when this phone was signed out.")),
)

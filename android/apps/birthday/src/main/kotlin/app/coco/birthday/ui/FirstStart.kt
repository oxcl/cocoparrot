package app.coco.birthday.ui

import android.Manifest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Star
import app.coco.birthday.BirthdayBrand
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.ForReminders
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture

/** Asked for at the first start, and again by what needs it. */
val ForContacts = AppPermission(
  Icons.Outlined.Contacts, "Contacts", "To find birthdays and names as you type, and to write a birthday back.",
  listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS),
)

/** What Coco Birthday says and asks at its first start. */
val BirthdayOnboarding = Onboarding(
  appName = BirthdayBrand.appName,
  slides = listOf(
    Slide("Never miss a birthday", "Everyone's birthday in one list, with who is next at the top and how old they turn.") {
      SlidePicture(Icons.Outlined.Cake, listOf(Icons.Outlined.Celebration, Icons.Outlined.CardGiftcard, Icons.Outlined.Favorite), it)
    },
    Slide("Your contacts are a start", "Take the birthdays that are in your contacts already, and add the others in a few seconds.") {
      SlidePicture(Icons.Outlined.Contacts, listOf(Icons.Outlined.PersonAdd, Icons.Outlined.Star, Icons.Outlined.Edit), it)
    },
    Slide("Reminded in time", "Coco Cloud rings on the day, or some days before for those who get a present.") {
      SlidePicture(Icons.Outlined.NotificationsActive, listOf(Icons.Outlined.Event, Icons.Outlined.Schedule, Icons.Outlined.CardGiftcard), it)
    },
  ),
  permissions = listOf(ForContacts, ForReminders),
  syncs = "your birthdays",
)

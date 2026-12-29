package app.coco.mail

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Star
import androidx.compose.runtime.Composable
import app.coco.core.cloud.CloudScreen
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.Gain
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission

val ForNewMail = notificationPermission("To tell you when new mail arrives.")

/** What Coco Mail says and asks at its first start. Nothing about the server: without one there is no app, so [NeedsServer] comes by itself. */
val MailOnboarding = Onboarding(
    appName = MailBrand.appName,
    slides = listOf(
        Slide("All your mail in one place", "Gmail, Outlook, Proton, other mailboxes and your own domains, in one inbox.") {
            SlidePicture(Icons.Outlined.Inbox, listOf(Icons.Outlined.Mail, Icons.Outlined.AlternateEmail, Icons.Outlined.Star), it)
        },
        Slide("Room to write", "Formatted text, links, pictures and lists. Without a connection your mail waits, and goes out later.") {
            SlidePicture(Icons.Outlined.Edit, listOf(Icons.Outlined.Image, Icons.Outlined.Link, Icons.Outlined.AlternateEmail), it)
        },
        Slide("Dealt with in a moment", "Answer, archive or mark as read, one mail or many, and take it back when it was a mistake.") {
            SlidePicture(Icons.Outlined.NotificationsActive, listOf(Icons.Outlined.Archive, Icons.Outlined.MarkEmailRead, Icons.Outlined.Bolt), it)
        },
    ),
    permissions = listOf(ForNewMail),
    gains = listOf(
        Gain(Icons.Outlined.Inbox, "All your mail", "It watches your mailboxes, and tells this phone about new mail"),
        Gain(Icons.Outlined.Edit, "Sent for you", "What you write goes out, also when this phone is off"),
        Gain(Icons.Outlined.Devices, "On all your devices", "Your mail on your other phones and in the browser"),
    ),
    ai = "translates your mail",
    notifications = NOTIFICATIONS_ABOUT,
)

/** The app while nobody is signed in: there is no mail without a server. */
@Composable
fun NeedsServer(vm: AppViewModel) = CloudScreen(vm.account, MailBrand.appName, MailOnboarding.gains, CloudSync.shared, onDone = {}, onBack = null) // the view model follows the account by itself

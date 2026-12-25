package app.coco.mail

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.push.CocoNotifier
import app.coco.core.ui.BrandName
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote

/** What Coco Mail says and asks at its first start. It can't set up its server itself yet, so there is nothing about sync. */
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
    permissions = listOf(
        AppPermission(
            Icons.Outlined.Notifications, "Notifications", "To tell you when new mail arrives.",
            listOf(Manifest.permission.POST_NOTIFICATIONS), granted = CocoNotifier::canPost,
        ),
    ),
    ai = "translates your mail",
    notifications = NOTIFICATIONS_ABOUT,
)

/** The app while nobody is signed in: why there is no mail here yet, and what to do about it. [problem]: why somebody was signed out. */
@Composable
fun NeedsServer(vm: AppViewModel, problem: String?) {
    var signingIn by rememberSaveable { mutableStateOf(false) }
    if (signingIn) {
        BackHandler { signingIn = false }
        // The view model follows the account by itself.
        CocoSignInScreen(vm.account, MailBrand.appName, onSignedIn = {}, intro = problem, onBack = { signingIn = false })
        return
    }
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BrandName(Modifier.padding(bottom = 8.dp))
            problem?.let { SettingsNote(it, error = true) }
            Text("Coco Mail needs a server", style = MaterialTheme.typography.headlineSmall)
            Text(
                "The server watches your mailboxes, sends what you write and tells this phone about new mail. It is your own and runs on your own account.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "The app can't set one up for you yet. The guide shows how to do it on a Cloudflare account, on a computer.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrimaryButton({ signingIn = true }, Modifier.fillMaxWidth()) { Text("Sign in to my server") }
            SecondaryButton({ runCatching { links.openUri(GUIDE) } }, Modifier.fillMaxWidth()) { Text("Open the guide") }
        }
    }
}

private const val GUIDE = "https://github.com/oxcl/cocoparrot/blob/main/docs/DEPLOY.md#your-own-server"

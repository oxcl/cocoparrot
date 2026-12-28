package app.coco.jobs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.cloud.CloudScreen
import app.coco.core.cloud.CloudSync
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.jobs.JobsBrand

/** What the notifications of a server are for. */
const val NOTIFICATIONS_ABOUT = "You are told when a follow-up is due. With an assistant also when there is something to write, a job is ready to submit, or the assistant failed or went quiet."

val ForNotices = notificationPermission("To tell you when something needs you, like an application that is ready to submit. Reminders from Coco Cloud then have this app's icon too.")

internal const val SYNCS = "your jobs"

/** What the server is for besides, and what a free one doesn't do. Said before anyone starts to set one up. */
internal const val SERVER_NOTE = "Your jobs move to the server, and the app then needs the internet to change them. An assistant you connect, like Claude, can work on them there.\n\n" +
  "Tracking jobs works on Cloudflare's free plan. Documents and your photo need its file storage, which asks for a card, and PDFs of CVs also its paid plan. You can turn those on later."

/** What keeping files is for, and what it takes. The web says the same (web/control.tsx). */
internal const val FILES_NOTE = "For documents on your profile, your photo, and the PDFs of CVs an assistant makes. Everything else works without.\n\n" +
  "Files are kept in Cloudflare's R2 storage. Cloudflare asks for a card for it, and small amounts are free. Turn R2 on in your Cloudflare dashboard first. " +
  "Making the PDFs also needs Workers Paid, Cloudflare's paid plan."

/** What Coco Jobs says and asks at its first start. */
val JobsOnboarding = Onboarding(
  appName = JobsBrand.appName,
  slides = listOf(
    Slide("Every job in one place", "Share a job from your browser, or type it in. It is kept on this phone, without an account.") {
      SlidePicture(Icons.Outlined.WorkOutline, listOf(Icons.Outlined.Link, Icons.Outlined.Edit, Icons.Outlined.Star), it)
    },
    Slide("Know where each one stands", "Saved, applied, interview, offer: one touch changes it. Your notes and the people you talk to are kept with the job.") {
      SlidePicture(Icons.Outlined.Flag, listOf(Icons.AutoMirrored.Outlined.Send, Icons.Outlined.Person, Icons.Outlined.Edit), it)
    },
    Slide("Nothing is forgotten", "Today shows what is due: a deadline, a follow-up, an offer to answer. Coco Cloud on this phone reminds you.") {
      SlidePicture(Icons.Outlined.Today, listOf(Icons.Outlined.Event, Icons.Outlined.NotificationsActive, Icons.Outlined.Star), it)
    },
  ),
  permissions = listOf(ForNotices),
  syncs = SYNCS,
  serverNote = SERVER_NOTE,
  ai = "reads your jobs, writes resumes and letters, and answers when you ask Coco",
  files = FILES_NOTE,
  notifications = NOTIFICATIONS_ABOUT,
)

/** Back to the server that ended the session. */
@Composable
fun SignInAgainScreen(onBack: () -> Unit) {
  val sync = CloudSync.shared
  // The server this app set up has no password: Coco on this phone lets the app in again. For another one there is a password.
  val setUpHere = remember { sync.state.value.access != null }
  if (!setUpHere) return CocoSignInScreen(CocoAuth.account, JobsBrand.appName, onSignedIn = {}, onBack = onBack)
  val leave = { sync.dismiss(); onBack() }
  BackHandler(onBack = leave)
  CloudScreen(CocoAuth.account, JobsBrand.appName, JobsOnboarding.gains, sync, onDone = {}, onBack = leave)
}

package app.coco.jobs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.auth.EndedSession
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.SyncScreen
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.core.ui.IconTile
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.Tones
import app.coco.core.update.AboutSection
import app.coco.jobs.BuildConfig
import app.coco.jobs.JobsBrand

/** What the notifications are for. */
const val NOTIFICATIONS_ABOUT = "You are told when there is something to write, a job is ready to submit, a follow-up is due, or an agent failed or went quiet."

val ForNotices = notificationPermission("To tell you when something needs you, like an application that is ready to submit.")

private const val SYNCS = "your jobs"

/** Why there is a server, and what it may cost. Said before anyone starts to set one up. */
private const val SERVER_WHY = "Your jobs, your profile and your CVs are on a server of your own, on your Cloudflare account. The assistant that works for you " +
  "reaches them there, also while your phone is off.\n\n" +
  "It keeps files in Cloudflare's R2 storage. Turn R2 on in your Cloudflare dashboard first: Cloudflare asks for a card, and small amounts are free. " +
  "Making CVs needs Cloudflare's paid Workers plan."

/** What Coco Jobs says and asks at its first start. */
val JobsOnboarding = Onboarding(
  appName = JobsBrand.appName,
  slides = listOf(
    Slide("Your job search, in one place", "Say what you look for. The assistant you connect, like Claude or ChatGPT, finds jobs and tells you which are worth it.") {
      SlidePicture(Icons.Outlined.WorkOutline, listOf(Icons.Outlined.Search, Icons.Outlined.Star, Icons.Outlined.SmartToy), it)
    },
    Slide("A CV for every job", "Write down once what you have done. Each application gets a one-page CV and a letter made from it.") {
      SlidePicture(Icons.Outlined.Description, listOf(Icons.Outlined.Person, Icons.Outlined.Edit, Icons.Outlined.Link), it)
    },
    Slide("You decide and you send", "Today shows what needs you, a few things at a time. Nothing is sent to a company without you.") {
      SlidePicture(Icons.Outlined.Today, listOf(Icons.Outlined.Checklist, Icons.AutoMirrored.Outlined.Send, Icons.Outlined.NotificationsActive), it)
    },
  ),
  permissions = listOf(ForNotices),
  syncs = SYNCS,
  needsServer = SERVER_WHY,
  ai = "answers what you write on a job",
  notifications = NOTIFICATIONS_ABOUT,
)

/** What a tab is for, while there is nothing to show in it. */
private class Preview(val title: String, val points: List<Triple<ImageVector, String, String>>)

private val PREVIEWS = listOf(
  Preview("Today", listOf(
    Triple(Icons.Outlined.Checklist, "What needs you", "A question about your experience, an application to submit, a follow-up that is due. Each with everything needed to do it."),
    Triple(Icons.Outlined.NotificationsActive, "You are told", "A notification comes when something is waiting, so you needn't look."),
  )),
  Preview("Jobs", listOf(
    Triple(Icons.Outlined.Search, "Found for you", "Your assistant looks for jobs that fit and says what speaks for and against each."),
    Triple(Icons.Outlined.Link, "Or added by you", "Share a job from your browser to Coco Jobs."),
    Triple(Icons.Outlined.Description, "Ready to send", "A CV and a letter for each application, and what is known about the company."),
  )),
  Preview("Profile", listOf(
    Triple(Icons.Outlined.Person, "What you have done", "Work, projects, education and skills, in your own words. CVs are made only from what is here."),
    Triple(Icons.Outlined.Description, "Your resumes", "Pick what each one shows and save it as a PDF."),
  )),
  Preview("Control", listOf(
    Triple(Icons.Outlined.SmartToy, "Your assistants", "Connect Claude, ChatGPT or another one that speaks MCP, and choose what it may do."),
    Triple(Icons.Outlined.Tune, "What they did", "Every step is listed, and most can be undone."),
  )),
)

/**
 * The app while nobody is signed in: its tabs, each saying what it is for, and the way to a server. [ended]: the server
 * ended the session. What was written and not sent stays, and is there again after signing in.
 */
@Composable
fun WithoutServer(ended: EndedSession?) {
  var settingUp by rememberSaveable { mutableStateOf(false) }
  val sync = CloudSync.shared
  val own = sync.state.collectAsStateWithLifecycle().value.access
  if (settingUp) {
    val leave = { sync.dismiss(); settingUp = false }
    BackHandler(onBack = leave)
    // A server somebody else set up, or by hand: there is a password for it.
    if (ended != null && own == null) return CocoSignInScreen(CocoAuth.account, JobsBrand.appName, onSignedIn = {}, onBack = leave)
    // Signed in, the app itself takes the place of all this.
    return SyncScreen(CocoAuth.account, JobsBrand.appName, SYNCS, sync, onBack = leave, onDone = {}, title = "Your server", why = SERVER_WHY)
  }
  Previews(ended) {
    // The server this app set up has no password: the app lets itself in again.
    if (ended != null && own != null) sync.connect(own) {}
    settingUp = true
  }
}

@Composable
fun Previews(ended: EndedSession?, onSetUp: () -> Unit) {
  var tab by rememberSaveable { mutableIntStateOf(TODAY) }
  val shared by LocalNewJob.current.state.collectAsStateWithLifecycle()
  TabbedHome(TABS, tab, { tab = it }) { shown ->
    val preview = PREVIEWS[shown]
    ListScreen(preview.title, onBack = null, undo = {}) {
      if (ended != null) item {
        NoticeCard(ended.reason, text = "Your jobs are on your server. What you wrote and didn't send yet is kept on this phone.", tone = Tones.Amber, action = "Sign in", onAction = onSetUp)
      }
      shared?.let { if (it.text.isNotBlank()) item { NoticeCard("A job is waiting to be added", text = "It is kept on this phone until you are signed in to your server.") } }
      preview.points.forEach { (icon, title, text) ->
        item {
          PaddedCard {
            IconTile(icon)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Hint(text)
          }
        }
      }
      if (ended == null) item {
        PaddedCard {
          Text("${JobsBrand.appName} needs a server", style = MaterialTheme.typography.titleMedium)
          Hint(SERVER_WHY)
          PrimaryButton(onSetUp, Modifier.fillMaxWidth()) { Text("Set up or sign in") }
        }
      }
      if (shown == TABS.lastIndex) item { AboutSection(JobsBrand.appName, BuildConfig.VERSION_NAME) }
    }
  }
}

package app.coco.jobs.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.EndedSession
import app.coco.core.cloud.SyncRow
import app.coco.core.handover.CalendarBanner
import app.coco.core.handover.CalendarReminders
import app.coco.core.handover.CalendarState
import app.coco.core.handover.openCalendar
import app.coco.core.ui.BottomTab
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.Tones
import app.coco.core.ui.rememberListSelection
import app.coco.core.update.AboutSection
import app.coco.jobs.AddJob
import app.coco.jobs.BuildConfig
import app.coco.jobs.JobsBrand
import app.coco.jobs.OpenAccount
import app.coco.jobs.OpenAgents
import app.coco.jobs.SignInAgain
import app.coco.jobs.data.Moving
import app.coco.jobs.data.PhoneData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val PHONE_TABS = listOf(
  BottomTab("Today", Icons.Outlined.Today),
  BottomTab("Jobs", Icons.Outlined.WorkOutline),
  BottomTab("Settings", Icons.Outlined.Settings),
)

/** The tabs without a server. [ended]: there was one, and it ended the session. */
@Composable
fun PhoneHome(phone: PhoneData, tab: Int, onTab: (Int) -> Unit, ended: EndedSession?, go: (NavKey) -> Unit) {
  val jobs by phone.jobs.list.collectAsStateWithLifecycle()
  val held by phone.tracker.held.collectAsStateWithLifecycle()
  LaunchedEffect(phone) { phone.tracker.count() }
  val ids = remember(jobs, tab) { if (tab == JOBS) jobs.jobs.map { it.id } else emptyList() }
  val selection = rememberListSelection(ids)
  val above = listOfNotNull<@Composable () -> Unit>(
    ended?.let { { SessionEnded(it, go) } },
    // Only once there is something to remind of.
    if (held?.reminds == true) ({ CalendarBanner(download = BuildConfig.CALENDAR_DOWNLOAD) }) else null,
  )
  TabbedHome(PHONE_TABS, tab, onTab, if (selection.active) rememberJobActions(jobs.jobs, selection, phone.jobs) else null) { shown ->
    when (shown) {
      TODAY -> TodayTab(go, above = above, nothing = { held?.let { if (it.jobs == 0) FirstJob { go(AddJob) } else Hint("Nothing is due. Deadlines, follow-ups and offers to answer will be here.") } })
      JOBS -> JobsTab(selection, go)
      else -> PhoneSettingsTab(ended, go)
    }
  }
}

/** What there is to do in an empty app. */
@Composable
private fun FirstJob(onAdd: () -> Unit) = PaddedCard {
  Text("Add your first job", style = MaterialTheme.typography.titleMedium)
  Text("One you may apply for, or have applied for. A title or a company is enough.")
  PrimaryButton(onAdd, Modifier.fillMaxWidth(), icon = Icons.Outlined.Add) { Text("Add a job") }
  Hint("From your browser it is quicker: open the job there, tap Share and choose ${JobsBrand.appName}.")
}

@Composable
private fun SessionEnded(ended: EndedSession, go: (NavKey) -> Unit) = NoticeCard(
  ended.reason,
  text = "The jobs on your server are here again when you sign in. What you add until then is kept on this phone.",
  tone = Tones.Amber,
  action = "Sign in",
  onAction = { go(SignInAgain) },
)

@Composable
private fun PhoneSettingsTab(ended: EndedSession?, go: (NavKey) -> Unit) {
  ListScreen("Settings", onBack = null) {
    if (ended != null) item { SessionEnded(ended, go) }
    item { RemindersSection(pushed = false) }
    if (ended == null) item { SyncRow(CocoAuth.account, SYNCS, onSetUp = { go(OpenAccount) }, onAccount = { go(OpenAccount) }) }
    item { AssistantsEntry { go(OpenAgents) } }
    item { AboutSection(JobsBrand.appName, BuildConfig.VERSION_NAME) }
  }
}

/** Who reminds of what. [pushed]: the server notifies this phone of a follow-up itself. */
@Composable
fun RemindersSection(pushed: Boolean) = SettingsSection("Reminders") {
  val context = LocalContext.current
  val calendar by CalendarReminders.state.collectAsStateWithLifecycle()
  CalendarBanner(download = BuildConfig.CALENDAR_DOWNLOAD)
  SettingsNote("Coco Calendar reminds you at 9:00: the day before a deadline and on the day" + if (pushed) ". When a follow-up is due, your server notifies you." else ", and when a follow-up is due.")
  if (calendar != CalendarState.MISSING) SecondaryButton(onClick = { openCalendar(context) }) { Text("Open Coco Calendar") }
}

/** The jobs that were on the phone before there was a server, on their way to it. */
class ToServer(val left: StateFlow<Moving?>, val again: () -> Unit)

val LocalToServer = staticCompositionLocalOf { ToServer(MutableStateFlow(null)) {} }

/** Says what didn't get to the server, so that nobody thinks it is lost. */
@Composable
fun StillOnThisPhone() {
  val move = LocalToServer.current
  val now = move.left.collectAsStateWithLifecycle().value ?: return
  val jobs = jobCount(now.left)
  if (now.problem == null) NoticeCard("$jobs on the way to your server", icon = Icons.Outlined.CloudSync)
  else NoticeCard("$jobs still only on this phone", text = "Your server didn't take ${if (now.left == 1) "it" else "them"}: ${now.problem}", tone = Tones.Amber, icon = Icons.Outlined.CloudSync, action = "Try again", onAction = move.again)
}

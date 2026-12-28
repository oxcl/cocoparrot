package app.coco.jobs

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.EndedSession
import app.coco.core.onboarding.AccountPage
import app.coco.core.onboarding.SetUpPage
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.close
import app.coco.jobs.data.Added
import app.coco.jobs.ui.ActivityScreen
import app.coco.jobs.ui.AddJobScreen
import app.coco.jobs.ui.AgentScreen
import app.coco.jobs.ui.AgentsScreen
import app.coco.jobs.ui.AskingCoco
import app.coco.jobs.ui.BasicsScreen
import app.coco.jobs.ui.BulletScreen
import app.coco.jobs.ui.ChatScreen
import app.coco.jobs.ui.ConnectScreen
import app.coco.jobs.ui.ContactScreen
import app.coco.jobs.ui.EntryFormScreen
import app.coco.jobs.ui.EntryScreen
import app.coco.jobs.ui.FindingJobs
import app.coco.jobs.ui.GuideScreen
import app.coco.jobs.ui.HistoryScreen
import app.coco.jobs.ui.HomeScreen
import app.coco.jobs.ui.IntroScreen
import app.coco.jobs.ui.JobFormScreen
import app.coco.jobs.ui.JobScreen
import app.coco.jobs.ui.JobsOnboarding
import app.coco.jobs.ui.LocalData
import app.coco.jobs.ui.LocalNewJob
import app.coco.jobs.ui.LocalUndo
import app.coco.jobs.ui.MaterialScreen
import app.coco.jobs.ui.NoteScreen
import app.coco.jobs.ui.OwnNoteScreen
import app.coco.jobs.ui.PhoneHome
import app.coco.jobs.ui.PostingScreen
import app.coco.jobs.ui.ResumeEntryScreen
import app.coco.jobs.ui.ResumeFormScreen
import app.coco.jobs.ui.ResumeScreen
import app.coco.jobs.ui.ResumeSkillsScreen
import app.coco.jobs.ui.RunScreen
import app.coco.jobs.ui.SearchListScreen
import app.coco.jobs.ui.SearchListsScreen
import app.coco.jobs.ui.SearchScreen
import app.coco.jobs.ui.SearchWizardScreen
import app.coco.jobs.ui.SettingFieldScreen
import app.coco.jobs.ui.SettingsScreen
import app.coco.jobs.ui.SignInAgainScreen
import app.coco.jobs.ui.SkillsScreen
import app.coco.jobs.ui.TODAY
import app.coco.jobs.ui.TaskScreen
import app.coco.jobs.ui.TodayTab
import app.coco.jobs.ui.TrackJobScreen
import app.coco.jobs.ui.UndoBar
import app.coco.jobs.ui.WebsiteHookScreen
import app.coco.jobs.ui.assisted
import app.coco.jobs.ui.phoneAlone
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** The tabs. */
@Serializable data object Home : NavKey

/** Today on top of whatever was open, so a tap on a notification takes no half-filled form away. */
@Serializable data object ShowToday : NavKey

/** One thing to do in Today. [briefed]: what its job is was just told. */
@Serializable data class OpenTask(val itemId: String, val briefed: Boolean = false) : NavKey

@Serializable data object EditBasics : NavKey

/** An introduction; a new one without [introId]. */
@Serializable data class EditIntro(val introId: String? = null) : NavKey

/** A group of skills; a new one without [groupId]. */
@Serializable data class EditSkills(val groupId: String? = null) : NavKey

@Serializable data class OpenResume(val resumeId: String) : NavKey

/** Name, title, introduction and page of a resume; a new one without [resumeId]. */
@Serializable data class EditResume(val resumeId: String? = null) : NavKey

/** What a resume shows of an entry. */
@Serializable data class EditResumeEntry(val resumeId: String, val entryId: String) : NavKey

@Serializable data class EditResumeSkills(val resumeId: String) : NavKey

@Serializable data class OpenEntry(val entryId: String) : NavKey

/** The fields of [entryId], or of a new entry, of the given [type]. */
@Serializable data class EditEntry(val type: String, val entryId: String? = null) : NavKey

/** One piece of material, or without [materialId] a new one; [entryId] null: about the owner in general. */
@Serializable data class EditMaterial(val entryId: String?, val materialId: String? = null) : NavKey

@Serializable data class EditBullet(val entryId: String, val bulletId: String? = null) : NavKey

@Serializable data class OpenJob(val jobId: String) : NavKey

@Serializable data class EditJob(val jobId: String) : NavKey

/** The whole text of a job's ad. */
@Serializable data class OpenPosting(val jobId: String) : NavKey

/** A note or a message on a job; a new note without [noteId]. */
@Serializable data class EditNote(val jobId: String, val noteId: String? = null) : NavKey

/** Somebody to do with a job; a new one without [contactId]. */
@Serializable data class EditContact(val jobId: String, val contactId: String? = null) : NavKey

/** A job being added, typed or shared: what it holds so far is in data/NewJobDraft.kt. */
@Serializable data object AddJob : NavKey

@Serializable data object OpenHistory : NavKey

/** One row of the history. */
@Serializable data class OpenActivity(val id: Long) : NavKey

@Serializable data class OpenRun(val runId: String) : NavKey

@Serializable data object OpenSearch : NavKey

/** A search, in steps; a new one without [searchId]. */
@Serializable data class EditSearch(val searchId: String? = null) : NavKey

/** The lists that hold for every search. */
@Serializable data object OpenSearchLists : NavKey

/** One of the lists that hold for every search (ui/ControlFormat.kt). */
@Serializable data class EditSearchList(val field: String) : NavKey

@Serializable data object OpenAgents : NavKey

/** An agent; a new one without [agentId]. */
@Serializable data class EditAgent(val agentId: String? = null) : NavKey

/** The agents' guide, as [agentId] reads it or as one with every right. */
@Serializable data class OpenGuide(val agentId: String? = null) : NavKey

/** How an assistant is connected to the MCP server. */
@Serializable data object OpenConnect : NavKey

@Serializable data object OpenSettings : NavKey

/** Where the public part of the profile is sent. */
@Serializable data object OpenWebsiteHook : NavKey

@Serializable data class EditSetting(val field: String) : NavKey

/** The account, the server, AI and notifications, from Settings. */
@Serializable data object OpenAccount : NavKey

/** Setting up a server for what was just touched. */
@Serializable data object SetUp : NavKey

/** The talk with Coco about all the jobs. */
@Serializable data object OpenChat : NavKey

/** Signing in to the server that ended the session. */
@Serializable data object SignInAgain : NavKey

/**
 * The app, with a server or without. [toToday] gets a value whenever Today is to be shown (a tap on a notification).
 * [ended]: the server ended the session.
 */
@Composable
fun MainNavigation(toToday: Flow<Unit>, ended: EndedSession? = null) {
  val backStack = rememberNavBackStack(Home)
  var tab by rememberSaveable { mutableIntStateOf(TODAY) }
  // The way back from [page].
  fun close(page: NavKey): () -> Unit = { backStack.close(page) }
  val go: (NavKey) -> Unit = { backStack.add(it) }
  val data = LocalData.current
  val app = LocalContext.current.applicationContext
  val draftJob = LocalNewJob.current
  // Outlives the screens: what was saved or deleted on one can be undone on the one it leads back to.
  val scope = rememberCoroutineScope()
  val undo = remember(data) { UndoBar(SnackbarHostState(), scope, data::undo) }
  val phone = phoneAlone()
  val assisted = assisted()
  // Signed in or out: the jobs are others, so what was open of them closes. A page of the account finishes what it does.
  var alone by rememberSaveable { mutableStateOf(phone != null) }
  LaunchedEffect(phone) {
    if (alone == (phone != null)) return@LaunchedEffect
    alone = phone != null
    tab = TODAY
    // Signed in, the jobs of this phone go to the server as they are: one that Coco is to prepare stays open.
    backStack.removeAll { it != Home && (alone || it != OpenAccount && it != SetUp && it !is OpenJob) }
  }
  // A job shared from another app, now or before signing in, waits for an answer.
  val newJob by draftJob.state.collectAsStateWithLifecycle()
  LaunchedEffect(newJob?.id) { if (newJob != null && AddJob !in backStack) go(AddJob) }
  LaunchedEffect(toToday) {
    toToday.collect {
      backStack.remove(ShowToday)
      if (backStack.last() == Home) tab = TODAY else go(ShowToday)
    }
  }
  CompositionLocalProvider(LocalUndo provides undo) {
    NavDisplay(
      backStack = backStack,
      onBack = { backStack.close(backStack.last()) },
      entryProvider = entryProvider {
        entry<Home> {
          // Here, above both, so that what was touched without a server goes on once there is one.
          val ask = rememberFeature(AskingCoco, onSetUp = { go(SetUp) }) { go(OpenChat) }
          val assistants = rememberFeature(FindingJobs, onSetUp = { go(SetUp) }) { go(OpenAgents) }
          if (phone != null) PhoneHome(phone, tab, { tab = it }, ended, ask, assistants, go) else HomeScreen(tab, { tab = it }, ask, go)
        }
        entry<ShowToday> { TodayTab(go, close(it), rememberFeature(AskingCoco, onSetUp = { go(SetUp) }) { go(OpenChat) }) }
        entry<OpenChat> { ChatScreen(go, close(it)) }
        entry<SetUp> { SetUpPage(JobsOnboarding, onClose = close(it)) }
        entry<OpenTask> { key ->
          // Only while it is the page in front: what is done on another page moves on when one comes back to it.
          TaskScreen(key.itemId, key.briefed, go, close(key)) { next, briefed -> if (backStack.last() == key) backStack[backStack.lastIndex] = OpenTask(next, briefed) }
        }
        entry<EditBasics> { BasicsScreen(close(it)) }
        entry<EditIntro> { IntroScreen(it.introId, close(it)) }
        entry<EditSkills> { SkillsScreen(it.groupId, close(it)) }
        entry<OpenResume> { ResumeScreen(it.resumeId, go, close(it)) }
        entry<EditResume> { key -> ResumeFormScreen(key.resumeId, onBack = close(key), onAdded = { id -> backStack.close(key); go(OpenResume(id)) }, onDeleted = { backStack.close(key); backStack.close(OpenResume(key.resumeId!!)) }) }
        entry<EditResumeEntry> { ResumeEntryScreen(it.resumeId, it.entryId, close(it)) }
        entry<EditResumeSkills> { ResumeSkillsScreen(it.resumeId, close(it)) }
        entry<OpenEntry> { EntryScreen(it.entryId, go, close(it)) }
        entry<EditEntry> { key ->
          EntryFormScreen(key.type, key.entryId, onBack = close(key), onAdded = { id -> backStack.close(key); go(OpenEntry(id)) })
        }
        entry<EditMaterial> { MaterialScreen(it.entryId, it.materialId, close(it)) }
        entry<EditBullet> { BulletScreen(it.entryId, it.bulletId, close(it)) }
        entry<OpenJob> { JobScreen(it.jobId, go, close(it)) }
        entry<EditJob> { JobFormScreen(it.jobId, close(it)) }
        entry<OpenPosting> { PostingScreen(it.jobId, close(it)) }
        entry<EditNote> { if (!assisted || it.noteId == null) OwnNoteScreen(it.jobId, it.noteId, close(it)) else NoteScreen(it.jobId, it.noteId, close(it)) }
        entry<EditContact> { ContactScreen(it.jobId, it.contactId, close(it)) }
        entry<AddJob> {
          val added = { it: Added ->
            val page = OpenJob(it.saved.job.id)
            backStack.close(AddJob)
            go(page)
            if (it.saved.duplicate) undo.tell("This job was here already")
            else undo.offer(if (assisted) "Added. An agent judges it next" else "Added", it.change, undone = { backStack.remove(page) })
          }
          if (assisted) AddJobScreen(close(AddJob), added) else TrackJobScreen(close(AddJob), added)
        }
        entry<OpenHistory> { HistoryScreen(go, close(it)) }
        entry<OpenActivity> { ActivityScreen(it.id, go, close(it)) }
        entry<OpenRun> { RunScreen(it.runId, go, close(it)) }
        entry<OpenSearch> { SearchScreen(go, close(it)) }
        entry<EditSearch> { SearchWizardScreen(it.searchId, close(it)) }
        entry<OpenSearchLists> { SearchListsScreen(go, close(it)) }
        entry<EditSearchList> { SearchListScreen(it.field, close(it)) }
        entry<OpenAgents> { AgentsScreen(go, close(it)) }
        entry<EditAgent> { AgentScreen(it.agentId, go, close(it)) }
        entry<OpenGuide> { GuideScreen(it.agentId, close(it)) }
        entry<OpenConnect> { ConnectScreen(close(it)) }
        entry<OpenWebsiteHook> { WebsiteHookScreen(close(it)) }
        entry<OpenSettings> { SettingsScreen(go, close(it)) }
        entry<EditSetting> { SettingFieldScreen(it.field, close(it)) }
        entry<SignInAgain> { SignInAgainScreen(close(it)) }
        entry<OpenAccount> {
          AccountPage(JobsOnboarding, onBack = close(OpenAccount), onSignOut = { JobsApp.of(app).signOut() }, unsent = { JobsApp.of(app).unsent() })
        }
      },
    )
  }
}

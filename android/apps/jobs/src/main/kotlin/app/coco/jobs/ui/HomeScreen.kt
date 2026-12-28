package app.coco.jobs.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavKey
import app.coco.core.handover.CloudBanner
import app.coco.core.ui.BottomTab
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.rememberListSelection
import app.coco.jobs.BuildConfig
import app.coco.jobs.data.ProfileRepository
import app.coco.jobs.data.ProfileResponse
import app.coco.jobs.data.failure
import app.coco.jobs.data.followUpsArePushed
import kotlinx.coroutines.launch

/** The last tab: what the assistants do, or without one only the settings. */
private fun tabs(assisted: Boolean) = listOf(
  BottomTab("Today", Icons.Outlined.Today),
  BottomTab("Jobs", Icons.Outlined.WorkOutline),
  BottomTab("Profile", Icons.Outlined.Person),
  if (assisted) BottomTab("Control", Icons.Outlined.Tune) else BottomTab("Settings", Icons.Outlined.Settings),
)
const val TODAY = 0
internal const val JOBS = 1
private const val PROFILE = 2

/** The four tabs of a server, [tab] shown. [onAsk] opens the talk with Coco. A selection in a list puts its actions where the tabs are. */
@Composable
fun HomeScreen(tab: Int, onTab: (Int) -> Unit, onAsk: () -> Unit, go: (NavKey) -> Unit) {
  val data = LocalServer.current
  val profile by data.profile.profile.collectAsStateWithLifecycle()
  val assisted = assisted()
  val due by data.due.collectAsStateWithLifecycle()
  val rings = due.any { it.deadline != null || !followUpsArePushed() }
  // Every time it is shown: an assistant is connected somewhere else, in a browser.
  LifecycleResumeEffect(data, tab) {
    val asking = lifecycleScope.launch {
      launch { failure { data.control.refreshAgents() } }
      // Also when no Coco Cloud is there to ask: then it is said that nothing rings.
      launch { data.refreshDue() }
    }
    onPauseOrDispose { asking.cancel() }
  }
  val jobs by data.jobs.list.collectAsStateWithLifecycle()

  val ids = remember(profile, jobs, tab) {
    when (tab) {
      JOBS -> jobs.jobs.map { it.id }
      PROFILE -> profile?.let { p -> p.entries.map { it.id } + p.general.map { it.id } }.orEmpty()
      else -> emptyList()
    }
  }
  val selection = rememberListSelection(ids)
  val actions = when {
    !selection.active -> null
    tab == JOBS -> rememberJobActions(jobs.jobs, selection, data.jobs)
    else -> profileActions(profile ?: ProfileResponse(), ids, selection, data.profile, LocalUndo.current)
  }

  TabbedHome(tabs(assisted), tab, onTab, actions) { shown ->
    when (shown) {
      // Only once there is something to remind of.
      TODAY -> TodayTab(go, onAsk = onAsk, above = listOfNotNull(if (!assisted && rings) ({ CloudBanner() }) else null))
      JOBS -> JobsTab(selection, go, onAsk)
      PROFILE -> ProfileTab(selection, go)
      else -> if (assisted) ControlTab(go) else SettingsScreen(go, onBack = null)
    }
  }
}

private fun profileActions(profile: ProfileResponse, ids: List<String>, selection: ListSelection, repo: ProfileRepository, undo: UndoBar) = listOf(
  selection.allAction(ids),
  SelectionAction("Delete", Icons.Outlined.Delete) {
    val entries = profile.entries.filter { it.id in selection }
    val material = profile.general.filter { it.id in selection }
    val count = entries.size + material.size
    undo.each(entries.map { it.id to null } + material.map { it.id to it }, if (count == 1) "Deleted" else "$count deleted", "Not all deleted") { (id, m) ->
      if (m == null) repo.deleteEntry(id) else repo.deleteMaterial(m)
    }
    selection.clear()
  },
)

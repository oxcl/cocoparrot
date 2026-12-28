package app.coco.jobs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.IconLine
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.Tones
import app.coco.core.ui.colors
import app.coco.jobs.AddJob
import app.coco.jobs.OpenJob
import app.coco.jobs.data.FILTER_CLOSED
import app.coco.jobs.data.FILTER_RUNNING
import app.coco.jobs.data.FILTER_SKIPPED
import app.coco.jobs.data.FILTER_SUBMITTED
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.failure
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TYPING_PAUSE_MS = 250L

/** Every job, by how far it is. A long-press selects; what can be done with the selection is where the tabs were. */
@Composable
fun JobsTab(selection: ListSelection, go: (NavKey) -> Unit, onAsk: () -> Unit) {
  val repo = LocalData.current.jobs
  val phone = phoneAlone()
  val assisted = assisted()
  /** The job whose status is being changed from the list. */
  var changing by remember { mutableStateOf<JobSummary?>(null) }
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val list by repo.list.collectAsStateWithLifecycle()
  var chosen by rememberSaveable { mutableStateOf<String?>(null) }
  var searching by rememberSaveable { mutableStateOf(false) }
  var typed by rememberSaveable { mutableStateOf("") }
  var opened by remember { mutableIntStateOf(0) }
  var refreshing by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  val query = typed.trim()

  val parts = if (assisted) JOB_FILTERS else trackerFilters(list.counts)
  // An assistant that comes or goes changes what there is to choose from.
  val filter = chosen?.takeIf { it in parts.map { (id, _) -> id } } ?: parts.first().first

  LifecycleResumeEffect(Unit) {
    opened++
    onPauseOrDispose {}
  }
  LaunchedEffect(filter, query, opened) {
    if (opened == 0) return@LaunchedEffect
    if (query.isNotEmpty() && query != list.query) delay(TYPING_PAUSE_MS)
    error = failure { repo.show(filter, query) }
  }
  fun leaveSearch() {
    searching = false
    typed = ""
  }
  BackHandler(enabled = searching && !selection.active, onBack = ::leaveSearch)

  CocoScaffold(
    topBar = {
      when {
        selection.active -> SelectionTopBar(selection)
        searching -> {
          val focus = remember { FocusRequester() }
          LaunchedEffect(Unit) { if (typed.isEmpty()) focus.requestFocus() }
          SearchInputBar(
            typed, { typed = it }, "Search jobs",
            leading = { IconButton(onClick = ::leaveSearch) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Leave the search") } },
            focusRequester = focus,
          )
        }
        else -> CocoTopBar("Jobs", actions = { AskCoco(onAsk); IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, "Search") } })
      }
    },
    snackbarHost = { undo.Host() },
    floatingActionButton = {
      if (!selection.active) CocoFab(Icons.Outlined.Add, "Add a job", { go(AddJob) })
    },
  ) { padding ->
    CocoPagedList(
      list.jobs,
      key = { it.id },
      modifier = Modifier.padding(padding),
      refreshing = refreshing,
      onRefresh = {
        scope.launch {
          refreshing = true
          error = failure { repo.refresh() }
          refreshing = false
        }
      },
      hasMore = list.next != null && error == null,
      onLoadMore = { scope.launch { failure { repo.more() }?.let { error = it } } },
      cards = true,
      emptyText = when {
        list.query.isNotEmpty() -> if (list.loaded) "Nothing here has “${list.query}” in its title, company, location or address." else "Searching…"
        list.loaded -> if (assisted) emptyText(list.filter) else trackerEmptyText(list.filter)
        error == null -> "Loading…"
        else -> null
      },
      header = {
        item(key = "filters") {
          ChipChoice(null, parts.map { (id, name) -> id to (list.counts[id]?.let { "$name $it" } ?: name) }, filter) { chosen = it }
        }
        error?.let { item(key = "offline") { Offline(it) } }
        if (phone == null) item(key = "moving") { StillOnThisPhone() }
      },
    ) { job -> JobCard(job, selection, onStatus = { changing = job }.takeIf { !assisted }) { go(OpenJob(job.id)) } }
  }
  if (!assisted) changing?.let { StatusSheet(listOf(it)) { changing = null } }
}

private fun trackerEmptyText(filter: String): String = when (filter) {
  FILTER_SUBMITTED -> "No applications sent yet. Touch the status of a saved job once you have applied."
  FILTER_CLOSED -> "Nothing here yet. Rejected and closed jobs will be."
  FILTER_SKIPPED -> "No skipped jobs."
  else -> "No saved jobs. Tap + to add one, or share its page to Coco Jobs from your browser."
}

private fun emptyText(filter: String): String = when (filter) {
  FILTER_RUNNING -> "No applications yet. A job is here from the moment its application is written until it comes to an end."
  FILTER_SKIPPED -> "No skipped jobs. The ones you or an agent decide against will be here, with the reason."
  FILTER_CLOSED -> "Nothing here yet. Rejected and closed jobs will be."
  else -> "Nothing is waiting. The jobs that agents find, and the ones you add, are here until their application is written. Tap + to add one, or share it to Coco Jobs from another app."
}

@Composable
private fun JobCard(job: JobSummary, selection: ListSelection, onStatus: (() -> Unit)?, onOpen: () -> Unit) {
  val lines = jobLines(job)
  ItemCard(
    title = jobTitle(job),
    time = job.postedOn?.let { postedText(it) }.orEmpty(),
    onClick = { if (selection.active) selection.toggle(job.id) else onOpen() },
    onLongClick = { selection.toggle(job.id) },
    selected = selection.tick(job.id),
    subtitle = job.company.ifBlank { null },
    body = { JobCardFacts(job, lines, onStatus.takeIf { !selection.active }) },
  )
}

/** Where and how much on lines of their own, then the pills side by side and what is said about them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.JobCardFacts(job: JobSummary, lines: JobLines, onStatus: (() -> Unit)?) {
  lines.location?.let { IconLine(Icons.Outlined.Place, it, description = "Location") }
  lines.salary?.let { IconLine(Icons.Outlined.Payments, it, description = "Salary") }
  if (!assisted()) {
    job.deadline?.let { IconLine(Icons.Outlined.Event, "Apply until ${bothDates(it)}") }
    lines.reason?.let { Hint(it) }
    StatusButton(job.status, onStatus)
    return
  }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    LabelPill(lines.status, tone = statusTone(job.status))
    lines.verdict?.let { LabelPill(it, tone = verdictTone(job.verdict)) }
    priorityWord(job.priority)?.let { LabelPill(it, tone = Tones.Neutral) }
  }
  lines.reason?.let { Hint(it) }
  lines.verdictLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
  lines.notes.forEach { Hint(it) }
}

/** How far a job is, as a button that changes it. While jobs are being selected it is only a label. */
@Composable
private fun StatusButton(status: String, onClick: (() -> Unit)?) {
  val (id, label) = trackerStatus(status)
  val tone = statusTone(id)
  if (onClick == null) return LabelPill(label, tone = tone)
  val (fill, ink) = tone.colors()
  Row(
    Modifier.padding(top = 4.dp).clip(RoundedCornerShape(18.dp)).background(fill).clickable(onClickLabel = "Change the status", role = Role.Button, onClick = onClick).heightIn(min = 40.dp).padding(start = 14.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, color = ink, style = MaterialTheme.typography.labelLarge)
    Icon(Icons.Outlined.ArrowDropDown, null, tint = ink)
  }
}

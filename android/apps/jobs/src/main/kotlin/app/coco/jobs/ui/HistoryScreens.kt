package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ActionBar
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.FactGroup
import app.coco.core.ui.Inset
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.Tones
import app.coco.jobs.OpenActivity
import app.coco.jobs.OpenJob
import app.coco.jobs.OpenRun
import app.coco.jobs.data.Activity
import app.coco.jobs.data.Change
import app.coco.jobs.data.Run
import app.coco.jobs.data.SkippedJob
import app.coco.jobs.data.failure
import kotlinx.coroutines.launch

/** A row of the history in a list: what happened, when and by whom. */
@Composable
fun ActivityCard(row: Activity, onOpen: (Activity) -> Unit) = ItemCard(
  title = AnnotatedString(preview(row.summary), SpanStyle(fontWeight = FontWeight.Medium)),
  onClick = { onOpen(row) },
  chip = if (row.undoneAt != null) "Undone" else null,
  snippet = "${momentText(row.at, use24Hour())}\n${byWhom(row.actor)}",
)

/** Everything that happened, by anyone, narrowed by what it was. */
@Composable
fun HistoryScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  var filter by rememberSaveable { mutableStateOf("all") }
  val assisted = assisted()
  FeedScreen("Activity", filter, null, go, onBack) { if (assisted) item(key = "filters") { ChipChoice(null, ACTIVITY_FILTERS, filter) { filter = it } } }
}

/** One round of an agent's work: what it was for, what came out of it, and everything it did. */
@Composable
fun RunScreen(runId: String, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val runs by control.runs.collectAsStateWithLifecycle()
  val run = runs[runId]
  FeedScreen("Run", "all", runId, go, onBack, alsoLoad = { control.refreshRun(runId) }) {
    if (run == null) return@FeedScreen
    item(key = "run") { RunFacts(run) }
    if (!run.skipped.isNullOrEmpty()) {
      item(key = "skipped") { SectionHeading("Looked at, not saved") }
      items(run.skipped) { SkippedFacts(it) }
    }
    item(key = "did") { SectionHeading("What it did") }
  }
}

@Composable
private fun RunFacts(run: Run) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  Text(run.purpose, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.headlineSmall)
  val time = use24Hour()
  FactGroup(
    listOfNotNull(
      "Agent" to run.agent,
      "Its name for the run" to run.key,
      "Started" to momentText(run.openedAt, time),
      "Finished" to (run.closedAt?.let { momentText(it, time) } ?: "Not yet"),
      run.looked?.let { "Jobs looked at" to it.toString() },
      run.found?.let { "Jobs found" to it.toString() },
      run.problems?.ifBlank { null }?.let { "Problems" to it },
    ),
  )
}

@Composable
private fun SkippedFacts(s: SkippedJob) = PaddedCard {
  Text(s.title, style = MaterialTheme.typography.titleSmall)
  Text(s.company, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  Text(s.reason)
  s.url?.let { OpenLink(it) }
}

/** History page by page, with [header] above it: all of it narrowed to [filter], or that of one run. */
@Composable
private fun FeedScreen(title: String, filter: String, runId: String?, go: (NavKey) -> Unit, onBack: () -> Unit, alsoLoad: suspend () -> Unit = {}, header: LazyListScope.() -> Unit) {
  val control = LocalServer.current.control
  val scope = rememberCoroutineScope()
  val feed = remember(filter, runId) { control.feed(filter, runId) }
  val page by feed.state.collectAsStateWithLifecycle()
  var refreshing by remember { mutableStateOf(false) }
  var pulled by remember { mutableIntStateOf(0) }
  var moreError by remember(feed) { mutableStateOf<String?>(null) }
  val error = rememberLoading(feed to pulled) {
    moreError = null
    try {
      alsoLoad()
      feed.refresh()
    } finally {
      refreshing = false
    }
  } ?: moreError

  Scaffold(
    topBar = { CocoTopBar(title, onBack) },
    snackbarHost = { LocalUndo.current.Host() },
  ) { padding ->
    CocoPagedList(
      page?.activity.orEmpty(),
      key = { it.id },
      modifier = Modifier.padding(padding),
      refreshing = refreshing,
      onRefresh = { refreshing = true; pulled++ },
      hasMore = page?.next != null && error == null,
      onLoadMore = { scope.launch { failure { feed.more() }?.let { moreError = it } } },
      cards = true,
      emptyText = if (page != null) "Nothing here yet." else if (error == null) "Loading…" else null,
      header = {
        error?.let { item(key = "offline") { Offline(it) } }
        header()
      },
    ) { row -> ActivityCard(row) { control.open(it); go(OpenActivity(it.id)) } }
  }
}

/** One row of the history: what changed from what to what, and taking it back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityScreen(id: Long, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val data = LocalServer.current
  val undo = LocalUndo.current
  val rows by data.control.rows.collectAsStateWithLifecycle()
  val row = rows[id]
  val error = rememberLoading(id) { data.control.refreshRow(id) }
  val profile = rememberProfile()
  var undoing by remember { mutableStateOf(false) }

  ListScreen(
    "What happened", onBack, error,
    bottomBar = {
      if (row?.canUndo == true) ActionBar {
        PrimaryButton(
          enabled = !undoing,
          onClick = {
            undoing = true
            undo.undo(Change(listOf(id), jobs = setOfNotNull(row.jobId))) {
              failure { data.control.refreshRow(id) }
              undoing = false
            }
          },
          modifier = Modifier.weight(1f),
        ) { Text(if (undoing) "Undoing…" else "Undo this") }
      }
    },
  ) {
    if (row == null) {
      if (error == null) item { Hint("Loading…") }
      return@ListScreen
    }
    item {
      PaddedCard {
        SelectionContainer { Text(row.summary, style = MaterialTheme.typography.titleLarge) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(byWhom(row.actor))
          Hint(momentText(row.at, use24Hour()))
        }
        row.undoneAt?.let { LabelPill("Undone ${momentText(it, use24Hour())}") }
        if (row.jobId != null || row.runId != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          row.jobId?.let { job -> SecondaryButton(onClick = { go(OpenJob(job)) }) { Text("Open the job") } }
          row.runId?.let { run -> SecondaryButton(onClick = { go(OpenRun(run)) }) { Text("Open the run") } }
        }
      }
    }
    item { Changed(row) { entry -> profile?.entries.orEmpty().firstOrNull { it.id == entry }?.let(::entryTitle) } }
  }
}

@Composable
private fun Changed(row: Activity, entryName: (String) -> String?) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    fieldChanges(row, use24Hour(), entryName).forEach { field ->
      PaddedCard {
        Text(field.label, style = MaterialTheme.typography.titleSmall)
        field.before?.let { before -> Inset("Before") { SelectionContainer { Text(before) } } }
        field.after?.let { after -> Inset("After", tone = Tones.Blue) { SelectionContainer { Text(after) } } }
      }
    }
  }
}

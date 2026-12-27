package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.LabelPill
import app.coco.core.ui.LocalBarSpace
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.jobs.OpenJob
import app.coco.jobs.OpenPosting
import app.coco.jobs.data.Job
import app.coco.jobs.data.JobRef
import app.coco.jobs.data.TodayItem

/**
 * One thing to do, on a page of its own: who the company is and what the job is, then everything needed to do it. Once
 * it is done, [onNext] shows what comes after it in Today, and [onBack] leaves when nothing does. [briefed]: the task
 * before was for the same job, so what the job is needn't be told again.
 */
@Composable
fun TaskScreen(id: String, briefed: Boolean, go: (NavKey) -> Unit, onBack: () -> Unit, onNext: (id: String, briefed: Boolean) -> Unit) {
  val data = LocalData.current
  val undo = LocalUndo.current
  val state by data.today.state.collectAsStateWithLifecycle()
  val item = rememberItem(id)
  val todo = state.shown?.let { it.top + it.todo }.orEmpty()
  val now = todo.indexOfFirst { it.id == id }
  /** Where it was in the list; what is there once it is done comes next. */
  var place by rememberSaveable { mutableIntStateOf(-1) }
  if (now >= 0) place = now
  val done = place >= 0 && state.shown != null && state.item(id) == null
  val show = { next: TodayItem -> onNext(next.id, next.job != null && next.job.id == item?.job?.id) }
  LaunchedEffect(done) { if (done) todo.getOrNull(place)?.let(show) ?: onBack() }

  CocoScaffold(
    topBar = { CocoTopBar("To do", onBack, if (now >= 0) "${now + 1} of ${todo.size}" else null) },
    snackbarHost = { undo.Host() },
    bottomBar = {
      val next = todo.getOrNull(now + 1).takeIf { now >= 0 }
      if (next != null) ActionBar { SecondaryButton(onClick = { show(next) }, modifier = Modifier.weight(1f)) { Text("Skip for now") } }
    },
  ) { padding ->
    if (item == null) return@CocoScaffold Waiting(if (state.shown == null) null else "This isn't in Today any more.", Modifier.padding(padding))
    Column(
      Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).padding(bottom = LocalBarSpace.current),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item.job?.let { Brief(it, briefed, go, deadlineBelow = item.data.deadline != null) }
      PaddedCard {
        LabelPill(itemType(item.type), tone = itemTone(item.type))
        Text(taskTitle(item), style = MaterialTheme.typography.titleLarge)
        itemText(item)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (id in state.going || done) Hint("One moment…") else TaskBody(item)
      }
    }
  }
}

private const val APPLY_UNTIL = "Apply until"

/** The facts of a job that are told without asking. */
private val MAIN_FACTS = setOf("Location", "Salary", APPLY_UNTIL)

/** What one has to know before doing something for a job: who they are, what the job is and why it fits. [deadlineBelow]: the task itself says until when. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Brief(ref: JobRef, briefed: Boolean, go: (NavKey) -> Unit, deadlineBelow: Boolean) {
  val jobs = LocalData.current.jobs
  val details by jobs.details.collectAsStateWithLifecycle()
  val job = details[ref.id]
  val failed = rememberLoading(ref.id) { jobs.refreshJob(ref.id) }
  var whole by rememberSaveable { mutableStateOf(false) }
  val company = job?.research?.let(::researchParts).orEmpty()
  val (main, rest) = job?.let(::jobFacts).orEmpty().filterNot { (name, _) -> deadlineBelow && name == APPLY_UNTIL }.partition { (name, _) -> name in MAIN_FACTS }
  val first = company.take(1) + listOfNotNull(job?.verdictLine?.ifBlank { null }?.let { "Why this job" to it }) + main
  val others = rest + company.drop(1)
  PaddedCard {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(ref.title.ifBlank { "This job" }, style = MaterialTheme.typography.titleLarge)
      if (ref.company.isNotBlank()) Text(ref.company, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (job == null) Hint(failed?.let { "What is known about the job can't be shown: $it" } ?: "Loading…")
    else {
      if (whole || !briefed) first.forEach { (name, text) -> Fact(name, text) }
      if (whole) More(job, others)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      if (briefed && first.isNotEmpty() || others.isNotEmpty() || job?.reasons.orEmpty().isNotEmpty()) TextButton(onClick = { whole = !whole }) { Text(if (whole) "Show less" else "Tell me more") }
      if (!job?.posting.isNullOrBlank()) TextButton(onClick = { go(OpenPosting(ref.id)) }) { Text("Read the ad") }
      TextButton(onClick = { go(OpenJob(ref.id)) }) { Text("Open the job") }
    }
  }
}

@Composable
private fun More(job: Job, facts: List<Pair<String, String>>) {
  facts.forEach { (name, text) -> Fact(name, text) }
  if (job.reasons.isEmpty()) return
  Text("For and against", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  job.reasons.forEach { Point { SelectionContainer { Text(it) } } }
}

package app.coco.jobs.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormDialog
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SelectionAction
import app.coco.jobs.data.CLOSED
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.JobsRepository
import app.coco.jobs.data.PhoneData
import app.coco.jobs.data.SKIPPED

/** What the server takes in one change of status. */
private const val AT_ONCE = 100

/** "1 job", "3 jobs". */
fun jobCount(n: Int): String = if (n == 1) "1 job" else "$n jobs"

/** Sets the status of [ids] and offers to undo all of it. [done] says what was done. */
fun UndoBar.setStatus(repo: JobsRepository, ids: Collection<String>, status: String, reason: String, done: String) =
  each(ids.chunked(AT_ONCE), done, "Not changed") { repo.setStatus(it, status, reason) }

/** Asks why a job is skipped; the reason may be left out. */
@Composable
fun SkipDialog(title: String, onDismiss: () -> Unit, onSkip: (reason: String) -> Unit) {
  var reason by rememberSaveable { mutableStateOf("") }
  FormDialog(title, "Skip", { onSkip(reason) }, onDismiss) { ReasonField(reason) { reason = it } }
}

/** Asks before a job is marked as sent, which freezes its CV and answers and can't be undone. */
@Composable
fun SubmittedDialog(job: String, onDismiss: () -> Unit, onSubmitted: () -> Unit) =
  FormDialog("Did you send the application?", "Yes, I sent it", onSubmitted, onDismiss) {
    Text("$job\n\nThe CV and the answers are kept as they are now. This can't be undone, but the status of the job can be changed.")
  }

/** Any status for what [title] names, with what it means and an optional reason. */
@Composable
fun StatusDialog(title: String, current: String?, onDismiss: () -> Unit, onChange: (status: String, reason: String) -> Unit) {
  var status by rememberSaveable { mutableStateOf(current) }
  var reason by rememberSaveable { mutableStateOf("") }
  FormDialog(title, "Change", { status?.let { onChange(it, reason) } }, onDismiss, enabled = status != null && status != current) {
    ChipChoice(null, JOB_STATUSES.map { it.id to it.label }, status) { status = it }
    status?.let { Hint(jobStatus(it).meaning) }
    ReasonField(reason) { reason = it }
  }
}

@Composable
private fun ReasonField(reason: String, onChange: (String) -> Unit) = CocoTextField(
  reason, onChange, Modifier.fillMaxWidth(),
  label = { Text("Reason, if you like") },
  keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
)

/** Without an assistant: the status, and on this phone alone also deleting. */
@Composable
private fun trackerActions(jobs: List<JobSummary>, chosen: List<JobSummary>, selection: ListSelection): List<SelectionAction> {
  val undo = LocalUndo.current
  val phone = phoneAlone()
  var choosing by remember { mutableStateOf(false) }
  if (choosing) StatusSheet(chosen) { choosing = false; selection.clear() }
  return listOfNotNull(
    selection.allAction(jobs.map { it.id }),
    SelectionAction("Status", Icons.Outlined.Flag) { choosing = true },
    if (phone == null) null else SelectionAction("Delete", Icons.Outlined.Delete) {
      val ids = chosen.map { it.id }
      undo.each(listOf(ids), if (ids.size == 1) "Deleted" else "${jobCount(ids.size)} deleted", "Not deleted") { phone.change(it) { delete(it) } }
      selection.clear()
    },
  )
}

private enum class Asking { Skip, More, Status }

/**
 * What can be done with the selected of [jobs], for the bar at the bottom; draws the questions it asks. Skip and
 * Bring back leave alone the jobs they aren't for (one that is ready must not start over because it was ticked too).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberJobActions(jobs: List<JobSummary>, selection: ListSelection, repo: JobsRepository): List<SelectionAction> {
  val undo = LocalUndo.current
  var asking by remember { mutableStateOf<Asking?>(null) }
  val chosen = jobs.filter { it.id in selection }
  if (!assisted()) return trackerActions(jobs, chosen, selection)

  fun set(targets: List<JobSummary>, status: String, reason: String, done: String) {
    val rest = chosen.size - targets.size
    undo.setStatus(repo, targets.map { it.id }, status, reason, "$done: ${jobCount(targets.size)}" + if (rest > 0) ". Left as they were: $rest" else "")
    asking = null
    selection.clear()
  }
  /** Those of the selection it is for ([can]), or null after saying that there are none. */
  fun fit(none: String, can: (JobSummary) -> Boolean): List<JobSummary>? = chosen.filter(can).ifEmpty { undo.tell("$none For anything else use More, Change status.", problem = true); null }

  when (asking) {
    Asking.Skip -> {
      val targets = chosen.filter { canSkip(it) }
      SkipDialog("Skip ${targets.singleOrNull()?.let(::jobTitle) ?: jobCount(targets.size)}?", { asking = null }) { set(targets, SKIPPED, it, "Skipped") }
    }
    Asking.Status -> StatusDialog("Change the status of ${jobCount(chosen.size)}", chosen.map { it.status }.distinct().singleOrNull(), { asking = null }) { status, reason ->
      set(chosen, status, reason, "Now ${jobStatus(status).label}")
    }
    Asking.More -> ModalBottomSheet(onDismissRequest = { asking = null }) {
      Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
        TextButton(onClick = { asking = Asking.Status }, Modifier.fillMaxWidth()) { Text("Change status") }
        TextButton(onClick = { set(chosen, CLOSED, "", "Closed") }, Modifier.fillMaxWidth()) { Text("Close") }
      }
    }
    null -> Unit
  }

  return listOf(
    selection.allAction(jobs.map { it.id }),
    SelectionAction("Skip", Icons.Outlined.Block) { if (fit("Only jobs that weren't sent can be skipped.", ::canSkip) != null) asking = Asking.Skip },
    SelectionAction("Bring back", Icons.Outlined.Replay) { fit("Only skipped, rejected and closed jobs can be brought back.", ::canBringBack)?.let { set(it, FOUND, "", "Brought back") } },
    SelectionAction("More", Icons.Outlined.MoreVert) { asking = Asking.More },
  )
}

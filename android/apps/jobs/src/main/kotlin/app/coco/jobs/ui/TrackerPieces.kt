package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.FormDialog
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.ItemCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SwitchRow
import app.coco.jobs.EditContact
import app.coco.jobs.EditNote
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.Contact
import app.coco.jobs.data.DUE_HOUR
import app.coco.jobs.data.FOLLOW_UP_DAYS
import app.coco.jobs.data.Job
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.Sent
import app.coco.jobs.data.newId
import java.time.LocalDate

/** How far [jobs] are, to be changed with one touch; "Applied" asks when. [onDone] once it is said, or left. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusSheet(jobs: List<JobSummary>, onDone: () -> Unit) {
  val undo = LocalUndo.current
  val repo = LocalData.current.jobs
  var applying by rememberSaveable { mutableStateOf(false) }
  if (applying) return AppliedDialog(jobs, onDone)
  val current = jobs.map { trackerStatus(it.status).id }.distinct().singleOrNull()
  ModalBottomSheet(onDismissRequest = onDone) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(jobs.singleOrNull()?.let(::jobTitle) ?: jobCount(jobs.size), style = MaterialTheme.typography.titleMedium)
      TRACKER_STATUSES.forEach { status ->
        ChoiceCard(status.label, status.meaning, selected = status.id == current, onClick = {
          when (status.id) {
            current -> onDone()
            SUBMITTED -> applying = true
            else -> {
              undo.setStatus(repo, jobs.map { it.id }, status.id, "", if (jobs.size == 1) "Status: ${status.label}" else "Status of ${jobCount(jobs.size)}: ${status.label}")
              onDone()
            }
          }
        })
      }
    }
  }
}

/** Asks when the application for [jobs] was sent (today), and offers to be reminded of it. */
@Composable
fun AppliedDialog(jobs: List<JobSummary>, onDone: () -> Unit) {
  val undo = LocalUndo.current
  val data = LocalData.current
  val today = LocalDate.now()
  var on by rememberSaveable { mutableStateOf(today.toString()) }
  var remind by rememberSaveable { mutableStateOf(true) }
  /** Null: a week after applying, wherever that day is moved. */
  var chosen by rememberSaveable { mutableStateOf<String?>(null) }
  val followUp = chosen ?: maxOf(LocalDate.parse(on).plusDays(FOLLOW_UP_DAYS), today.plusDays(1)).toString()
  FormDialog("When did you apply?", "Save", onConfirm = {
    val at = if (on == today.toString()) System.currentTimeMillis() else dayMillis(on)
    val sent = Sent(at, if (remind) dayMillis(followUp, DUE_HOUR) else null)
    undo.each(jobs.map { it.id }, "Applied", "Not changed") { data.applied(it, sent) }
    onDone()
  }, onDismiss = onDone) {
    DayField("Applied on", on, optional = false) { on = it ?: on }
    SwitchRow("Remind me to follow up", remind, { remind = it }, note = "If you haven't heard from them by then")
    if (remind) DayField("Follow up on", followUp, optional = false) { chosen = it }
  }
}

/** What the person wants to remember about a job, and what an assistant noted while there was one. */
fun LazyListScope.notes(job: Job, go: (NavKey) -> Unit) {
  item { SectionHeading("Notes") }
  items(job.notes, key = { "note:${it.id}" }) {
    ItemCard(preview(it.text), onClick = { go(EditNote(job.id, it.id)) }, snippet = (if (it.addedBy == BY_OWNER) "" else "${byWhom(it.addedBy)}, ") + momentText(it.createdAt, use24Hour()))
  }
  item(key = "note") { SecondaryButton(onClick = { go(EditNote(job.id)) }, icon = Icons.Outlined.Add) { Text("Write a note") } }
}

/** The people at a job: the person's own, who can be changed, and those an assistant found. */
fun LazyListScope.people(job: Job, go: (NavKey) -> Unit) {
  item { SectionHeading("People") }
  job.research?.contactsNote?.ifBlank { null }?.let { item { Hint(it, Modifier.padding(horizontal = 4.dp)) } }
  items(job.contacts, key = { "contact:${it.id}" }) { c -> PaddedCard(onClick = if (c.own) ({ go(EditContact(job.id, c.id)) }) else null) { ContactFacts(c) } }
  item(key = "contact") { SecondaryButton(onClick = { go(EditContact(job.id)) }, icon = Icons.Outlined.Add) { Text("Add a person") } }
}

/** What was done with a job that is only on this phone. */
fun LazyListScope.happened(job: Job) {
  item { SectionHeading("What happened") }
  item {
    PaddedCard {
      val time = use24Hour()
      job.activity.forEach { row ->
        Column {
          Text(row.summary, style = MaterialTheme.typography.titleSmall)
          Hint(momentText(row.at, time))
        }
      }
    }
  }
}

/** Somebody to write to or ask for: [contactId], or a new one. */
@Composable
fun ContactScreen(jobId: String, contactId: String?, onBack: () -> Unit) = FormScaffold(if (contactId == null) "Add a person" else "Person", onBack) {
  val repo = LocalData.current.jobs
  val job = rememberJob(jobId) ?: return@FormScaffold Hint("Loading…")
  val existing = contactId?.let { id -> rememberOpened(job.contacts.firstOrNull { it.id == id }) ?: return@FormScaffold Hint("This person isn't here any more.") }
  var c by rememberDraft(Contact.serializer()) { existing ?: Contact(newId()) }
  PaddedCard {
    Line(c.name, { c = c.copy(name = it) }, "Name")
    Line(c.role, { c = c.copy(role = it) }, "What they do there")
    Line(c.link, { c = c.copy(link = it) }, "Email, phone or web address", keyboard = KeyboardType.Email)
    LongText(c.facts, { c = c.copy(facts = it) }, "About them", minLines = 3)
  }
  FormEnd("Saved", existing?.let { "Remove this person" }, existing?.let { { repo.deletePerson(jobId, it.id) } }, onDone = onBack) { problem ->
    val person = c.copy(name = c.name.trim(), role = c.role.trim(), link = c.link.trim(), facts = c.facts.trim())
    when {
      person.name.isEmpty() -> { problem("Write the name"); null }
      existing == null -> repo.addPerson(jobId, person)
      else -> repo.savePerson(jobId, person)
    }
  }
}

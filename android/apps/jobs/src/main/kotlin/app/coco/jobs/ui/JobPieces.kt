package app.coco.jobs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CalendarDateField
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PickedDate
import app.coco.core.ui.PrimaryButton
import app.coco.jobs.data.newId
import app.coco.jobs.data.Job
import app.coco.jobs.data.SavedJob
import app.coco.jobs.data.failure
import app.coco.jobs.data.sharedAddress
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A job as it was opened, or as last seen; loaded when it isn't known yet. */
@Composable
private fun rememberJob(id: String): Job? {
  val repo = LocalData.current.jobs
  val jobs by repo.details.collectAsStateWithLifecycle()
  val job = jobs[id]
  LaunchedEffect(id, job == null) { if (job == null) failure { repo.refreshJob(id) } }
  return job
}

/** The whole text of the ad. */
@Composable
fun PostingScreen(jobId: String, onBack: () -> Unit) = FormScaffold("The ad", onBack) {
  val job = rememberJob(jobId) ?: return@FormScaffold Hint("Loading…")
  Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(jobTitle(job.summary()), style = MaterialTheme.typography.headlineSmall)
    if (job.company.isNotBlank()) Text(job.company, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
  PaddedCard { SelectionContainer { Text(job.posting) } }
}

/** A note on a job: [noteId], or a new one. */
@Composable
fun NoteScreen(jobId: String, noteId: String?, onBack: () -> Unit) = FormScaffold(if (noteId == null) "New note" else "Note", onBack) {
  val repo = LocalData.current.jobs
  val job = rememberJob(jobId) ?: return@FormScaffold Hint("Loading…")
  val existing = noteId?.let { id -> rememberOpened(job.notes.firstOrNull { it.id == id }) ?: return@FormScaffold Hint("It isn't here any more.") }
  val id = rememberSaveable { noteId ?: newId() }
  var text by rememberSaveable { mutableStateOf(existing?.text.orEmpty()) }

  Text(jobTitle(job.summary()), style = MaterialTheme.typography.titleMedium)
  if (existing != null) Hint("${byWhom(existing.addedBy)}, ${momentText(existing.createdAt, use24Hour())}") else Hint(NOTE_HINT)
  PaddedCard { LongText(text, { text = it }, "Note") }
  FormEnd(
    "Note saved",
    deleteLabel = existing?.let { "Delete this note" },
    delete = existing?.let { { repo.deleteNote(jobId, it.id) } },
    onDone = onBack,
  ) { problem ->
    when {
      text.isBlank() -> { problem("Write something first"); null }
      existing == null -> repo.addNote(jobId, id, text.trim())
      else -> repo.saveNote(jobId, id, text.trim())
    }
  }
}

const val NOTE_HINT = "Whoever works on this job next reads it too."

/** The facts of a job that can be corrected, as the form holds them. */
@Serializable
data class JobFacts(
  val title: String = "",
  val company: String = "",
  val location: String = "",
  val salary: String = "",
  val language: String = "",
  val visa: String = "",
  val postedOn: String? = null,
  val deadline: String? = null,
  val url: String = "",
  val posting: String = "",
)

fun factsOf(j: Job) = JobFacts(j.title, j.company, j.location, j.salary, j.language, j.visa, j.postedOn, j.deadline, j.url.orEmpty(), j.posting)

/** What of [now] differs from [before], as it is sent: only that, and null for what was emptied. Null when the address isn't one. */
fun changedFacts(before: JobFacts, now: JobFacts): JsonObject? {
  val changed = LinkedHashMap<String, JsonPrimitive>()
  fun text(name: String, was: String, value: String) { if (value.trim() != was) changed[name] = JsonPrimitive(value.trim()) }
  fun day(name: String, was: String?, value: String?) { if (value != was) changed[name] = value?.let(::JsonPrimitive) ?: JsonNull }
  text("title", before.title, now.title)
  text("company", before.company, now.company)
  text("location", before.location, now.location)
  text("salary", before.salary, now.salary)
  text("language", before.language, now.language)
  text("visa", before.visa, now.visa)
  day("postedOn", before.postedOn, now.postedOn)
  day("deadline", before.deadline, now.deadline)
  if (now.url.trim() != before.url) changed["url"] = if (now.url.isBlank()) JsonNull else JsonPrimitive(webAddress(now.url) ?: return null)
  text("posting", before.posting, now.posting)
  return JsonObject(changed)
}

/** Corrects what is known about a job, or fills in what an agent couldn't. */
@Composable
fun JobFormScreen(jobId: String, onBack: () -> Unit) = FormScaffold("The facts", onBack) {
  val repo = LocalData.current.jobs
  val job = rememberJob(jobId) ?: return@FormScaffold Hint("Loading…")
  // Compared with what the form opened with: what an agent changes meanwhile isn't put back.
  val before by rememberDraft(JobFacts.serializer()) { factsOf(job) }
  var f by rememberDraft(JobFacts.serializer()) { factsOf(job) }
  PaddedCard {
  Line(f.title, { f = f.copy(title = it) }, "Title")
  Line(f.company, { f = f.copy(company = it) }, "Company")
  Line(f.location, { f = f.copy(location = it) }, "Location")
  Line(f.salary, { f = f.copy(salary = it) }, "Salary")
  Line(f.language, { f = f.copy(language = it) }, "Language")
  Line(f.visa, { f = f.copy(visa = it) }, "Visa")
  DayField("Posted", f.postedOn) { f = f.copy(postedOn = it) }
  DayField("Apply until", f.deadline) { f = f.copy(deadline = it) }
  Line(f.url, { f = f.copy(url = it) }, "Web address", keyboard = KeyboardType.Uri)
  LongText(f.posting, { f = f.copy(posting = it) }, "The whole text of the ad")
  }
  FormEnd("Saved", onDone = onBack) { problem ->
    val changed = changedFacts(before, f)
    if (changed == null) {
      problem("That isn't a web address")
      null
    } else repo.save(jobId, changed)
  }
}

/** A day that may be unknown (null). */
@Composable
private fun DayField(label: String, iso: String?, onChange: (String?) -> Unit) = Column {
  CalendarDateField(
    iso?.let(CalDate::parseIso)?.let { PickedDate(Calendar.Gregorian, it.m, it.d, it.y) },
    { picked -> onChange(picked.year?.let { Cal.convert(CalDate(it, picked.month, picked.day), picked.calendar, Calendar.Gregorian).iso() }) },
    label = label,
    allowNoYear = false,
  )
  if (iso != null) TextButton(onClick = { onChange(null) }) { Text("Clear") }
}

/**
 * Adds a job from a link or the text of its ad, typed here or shared from another app (then it waits in the draft, also
 * while nobody is signed in). Nothing is sent before the owner confirms. Leaving throws it away.
 */
@Composable
fun AddJobScreen(onBack: () -> Unit, onAdded: (SavedJob) -> Unit) {
  val drafts = LocalNewJob.current
  val repo = LocalData.current.jobs
  val scope = rememberCoroutineScope()
  val state by drafts.state.collectAsStateWithLifecycle()
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) { if (state == null) drafts.start() }
  val leave = {
    drafts.clear()
    onBack()
  }
  BackHandler(onBack = leave)

  FormScaffold("Add a job", leave) {
    val draft = state ?: return@FormScaffold
    Hint("Paste the link to the job, or the whole text of its ad. An agent finds out the rest and judges it.")
    PaddedCard {
      LongText(draft.text, drafts::edit, "Link or text", enabled = !busy)
      if (draft.text.isNotBlank()) {
        ChipChoice("It is", listOf(LINK to "A link", TEXT to "The text of the ad"), if (draft.asLink) LINK else TEXT, enabled = !busy) { drafts.sendAs(it == LINK) }
        if (draft.asLink) sharedAddress(draft.text)?.let { Fact("The address that is added", it) }
      }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    PrimaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
      val job = draft.ready()
      if (job == null) {
        error = if (draft.asLink) "There must be exactly one web address in it" else "Paste a link or the text first"
        return@PrimaryButton
      }
      busy = true
      error = null
      scope.launch {
        error = failure {
          val saved = repo.add(job)
          drafts.clear()
          onAdded(saved)
        }?.let { "Not added: $it" }
        busy = false
      }
    }) { Text(if (busy) "Adding…" else "Add the job") }
  }
}

private const val LINK = "link"
private const val TEXT = "text"

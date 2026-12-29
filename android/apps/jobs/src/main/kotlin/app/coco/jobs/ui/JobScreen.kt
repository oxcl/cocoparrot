package app.coco.jobs.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.FactGroup
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PartTabs
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.Tones
import app.coco.jobs.EditBasics
import app.coco.jobs.EditJob
import app.coco.jobs.EditNote
import app.coco.jobs.OpenActivity
import app.coco.jobs.OpenEntry
import app.coco.jobs.OpenPosting
import app.coco.jobs.OpenRun
import app.coco.jobs.SetUp
import app.coco.jobs.data.Activity
import app.coco.jobs.data.BY_BASICS
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.CLOSED
import app.coco.jobs.data.Contact
import app.coco.jobs.data.Documents
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.FormAnswer
import app.coco.jobs.data.Job
import app.coco.jobs.data.JobsRepository
import app.coco.jobs.data.PdfInfo
import app.coco.jobs.data.PdfLater
import app.coco.jobs.data.READY
import app.coco.jobs.data.REJECTED
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.ServerData
import app.coco.jobs.data.failure
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val PDF = "application/pdf"

/** The list of history a job's page carries ends here. */
private const val HISTORY = 30

/** More than there is on a job's page above what was said; the list stops at its end. */
private const val ABOVE = 10

private enum class JobPart(val label: String) { Job("Job"), Resume("Resume"), Talk("Talk to Coco") }

/**
 * Everything about one job, in the order that serves before an interview: where it stands, why it fits, what they ask
 * for, who they are, whom to talk to, the answers to their form; then where it came
 * from and what happened. The resume for it and the talk about it with Coco are tabs of their own. Without an assistant
 * there are notes in place of the talk, and a resume only when one was made before.
 */
@Composable
fun JobScreen(jobId: String, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val data = LocalData.current
  val undo = LocalUndo.current
  val jobs by data.jobs.details.collectAsStateWithLifecycle()
  val job = jobs[jobId]
  // Just signed in, the server may not have it yet.
  val moving by LocalToServer.current.left.collectAsStateWithLifecycle()
  val error = rememberLoading(jobId to moving?.left) { data.jobs.refreshJob(jobId) }
  var part by rememberSaveable { mutableStateOf(JobPart.Job) }
  var skipping by remember { mutableStateOf(false) }
  var choosing by remember { mutableStateOf(false) }
  var submitting by remember { mutableStateOf(false) }
  val alone = phoneAlone() != null
  val assisted = assisted()

  /** What is on its way to Coco. */
  var sending by remember { mutableStateOf<String?>(null) }
  val list = rememberLazyListState()
  val said = job?.notes.orEmpty().size
  // The newest of what was said is at the end.
  LaunchedEffect(part, said, sending) { if (part == JobPart.Talk) list.scrollToItem(said + ABOVE) }

  val scope = rememberCoroutineScope()
  val prepare = rememberFeature(Preparing, onSetUp = { go(SetUp) }) {
    val server = data as? ServerData ?: return@rememberFeature
    scope.launch {
      val failed = failure { server.control.saveSettings(buildJsonObject { put("cocoWorks", true) }) }
      if (failed == null) failure { server.today.refresh() }
      undo.tell(failed?.let { "Not started: $it" } ?: "Coco starts within a minute, with this and your other saved jobs. You can turn it off in Settings", problem = failed != null)
    }
  }

  fun set(status: String, reason: String = "", done: String = jobStatus(status).label) = undo.setStatus(data.jobs, listOf(jobId), status, reason, done)

  ListScreen(
    "Job", onBack, error,
    bottomBar = {
      if (job != null && !assisted) TrackerActions(job, onApplied = { submitting = true }, onBringBack = { set(FOUND, done = "Saved again") })
      else if (job != null && part == JobPart.Talk) TalkComposer(job) { sending = it }
      else if (job != null) JobActions(
        job,
        onSkip = { skipping = true },
        onFillIn = { go(EditJob(jobId)) },
        onSubmitted = { submitting = true },
        onBringBack = { set(FOUND, done = "Brought back") },
      )
    },
    state = list,
  ) {
    if (job == null) {
      if (error == null) item { Hint("Loading…") }
      return@ListScreen
    }
    item { Head(job, onStatus = { choosing = true }, onEdit = { go(EditJob(jobId)) }) }
    if (!assisted && trackerStatus(job.status).id == FOUND) item { SecondaryButton(prepare, Modifier.fillMaxWidth(), icon = BY_COCO) { Text("Have Coco prepare this") } }
    val parts = JobPart.entries.filter { assisted || it == JobPart.Job || it == JobPart.Resume && job.cv != null }
    if (parts.size > 1) item { PartTabs(parts.map { it to it.label }, part) { part = it } }
    if (part == JobPart.Resume && part in parts) return@ListScreen resume(job, data.jobs, go)
    if (part == JobPart.Talk && part in parts) return@ListScreen talk(job, sending) { go(EditNote(jobId, it.id)) }
    item { KeyFacts(job) }
    if (assisted) verdict(job)
    posting(job) { go(OpenPosting(jobId)) }
    company(job)
    people(job, go)
    answers(job)
    if (!assisted) notes(job, go)
    if (!alone && (assisted || job.foundBy != BY_OWNER)) origin(job, go)
    if (alone) happened(job)
    else history(job, all = if (assisted) "Control, Activity" else "Settings, Activity") { row -> (data as? ServerData)?.control?.open(row); go(OpenActivity(row.id)) }
    if (!assisted) item {
      SecondaryButton(danger = true, onClick = { undo.each(listOf(jobId), "Deleted", "Not deleted") { id -> data.jobs.delete(listOf(id)).also { onBack() } } }) { Text("Delete this job") }
    }
  }

  if (skipping && job != null) SkipDialog("Skip ${jobTitle(job.summary())}?", { skipping = false }) { skipping = false; set(SKIPPED, it, "Skipped") }
  if (job != null && !assisted) {
    if (submitting) AppliedDialog(listOf(job.summary())) { submitting = false }
    if (choosing) StatusSheet(listOf(job.summary())) { choosing = false }
    return
  }
  if (submitting && job != null) SubmittedDialog(jobTitle(job.summary()), { submitting = false }) {
    submitting = false
    undo.each(listOf(jobId), "Marked as submitted", "Not changed") { data.jobs.submitted(it) }
  }
  if (choosing && job != null) StatusDialog("Change the status", job.status, { choosing = false }) { status, reason ->
    choosing = false
    set(status, reason, "Now ${jobStatus(status).label}")
  }
}

/** What comes next when only the person works on it. */
@Composable
private fun TrackerActions(job: Job, onApplied: () -> Unit, onBringBack: () -> Unit) {
  val (label, act) = when (trackerStatus(job.status).id) {
    FOUND -> "I applied" to onApplied
    REJECTED, CLOSED -> "Bring back" to onBringBack
    else -> return
  }
  ActionBar { PrimaryButton(act, Modifier.weight(1f)) { Text(label) } }
}

/** What usually comes next for a job in this status, within the thumb's reach. */
@Composable
private fun JobActions(job: Job, onSkip: () -> Unit, onFillIn: () -> Unit, onSubmitted: () -> Unit, onBringBack: () -> Unit) {
  val summary = job.summary()
  val main: Pair<String, () -> Unit>? = when {
    job.status == FOUND && job.needsDetails -> "Fill in the details" to onFillIn
    job.status == READY -> "I submitted it" to onSubmitted
    canBringBack(summary) -> "Bring back" to onBringBack
    else -> null
  }
  if (main == null && !canSkip(summary)) return
  ActionBar {
    if (canSkip(summary)) SecondaryButton(onSkip, Modifier.weight(1f)) { Text("Skip") }
    main?.let { (label, act) -> PrimaryButton(act, Modifier.weight(1.6f)) { Text(label) } }
  }
}

/** A fact with what it is called above it. */
@Composable
fun Fact(name: String, text: String) = Column {
  Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  SelectionContainer { Text(text) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Head(job: Job, onStatus: () -> Unit, onEdit: () -> Unit) {
  val summary = job.summary()
  val browser = LocalUriHandler.current
  val assisted = assisted()
  PaddedCard {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      SelectionContainer { Text(jobTitle(summary), style = MaterialTheme.typography.headlineSmall) }
      if (job.company.isNotBlank()) SelectionContainer { Text(job.company, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      LabelPill(statusLabel(job.status), tone = statusTone(if (assisted) job.status else trackerStatus(job.status).id))
      if (assisted) verdictWord(job.verdict)?.let { LabelPill(it, tone = verdictTone(job.verdict)) }
      if (assisted) priorityWord(job.priority)?.let { LabelPill(it, tone = Tones.Neutral) }
    }
    statusReason(summary)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      SecondaryButton(onClick = onStatus) { Text("Change status") }
      SecondaryButton(onClick = onEdit) { Text(if (assisted) "Change the facts" else "Edit") }
      job.url?.takeIf { webAddress(it) == it }?.let { url ->
        SecondaryButton(onClick = { runCatching { browser.openUri(url) } }, icon = Icons.AutoMirrored.Outlined.OpenInNew) { Text("Open on ${hostOf(url) ?: "the web"}") }
      }
    }
  }
}

/** Everything else that is known about the job and what happens next, grouped in one card. */
@Composable
private fun KeyFacts(job: Job) {
  val time = use24Hour()
  val plain = !assisted()
  FactGroup(
    jobFacts(job) + listOfNotNull(
      job.submittedAt?.let { if (plain) "Applied" to bothDates(dayIso(it)) else "Submitted" to momentText(it, time) },
      job.followUpAt?.let { "Follow up" to if (plain) bothDates(dayIso(it)) else momentText(it, time) },
      job.nextStep.ifBlank { null }?.let { "Next step" to it },
      if (job.items.isEmpty()) null else "Waiting for you in Today" to job.items.joinToString("\n") { it.title },
    ),
  )
}

private fun LazyListScope.verdict(job: Job) {
  val word = verdictWord(job.verdict) ?: return
  item { SectionHeading("Verdict") }
  item {
    PaddedCard {
      LabelPill(word, tone = verdictTone(job.verdict))
      if (job.verdictLine.isNotBlank()) Text(job.verdictLine, style = MaterialTheme.typography.titleMedium)
      job.reasons.forEach { Point { SelectionContainer { Text(it) } } }
    }
  }
}

/** One point of a list: a dot, and the text aligned beside it. */
@Composable
fun Point(text: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
  Text("•", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
  text()
}

private fun LazyListScope.posting(job: Job, onOpen: () -> Unit) {
  if (job.posting.isBlank()) return
  item { SectionHeading("What they ask for") }
  item { ItemCard(title = if (preview(job.posting) == job.posting) "The ad" else "The ad, tap to read all of it", onClick = onOpen, snippet = preview(job.posting)) }
}

private fun LazyListScope.company(job: Job) {
  val research = job.research ?: return
  item { SectionHeading("The company") }
  item {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      FactGroup(researchParts(research))
      Hint("Researched ${momentText(research.researchedAt, use24Hour())}", Modifier.padding(horizontal = 4.dp))
    }
  }
}

/** A person at the company: who they are, where to find them and what to talk about. */
@Composable
fun ContactFacts(c: Contact) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    CocoAvatar(c.name)
    Column(Modifier.weight(1f)) {
      SelectionContainer { Text(c.name, style = MaterialTheme.typography.titleMedium) }
      if (c.role.isNotBlank()) Text(c.role, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
  if (c.link.isNotBlank()) OpenLink(c.link)
  if (c.facts.isNotBlank()) Fact("About them", c.facts)
  if (c.matching.isNotBlank()) Fact("What you have in common", c.matching)
}

private fun LazyListScope.answers(job: Job) {
  if (job.answers.isEmpty()) return
  item { SectionHeading(if (job.submittedAt != null) "The answers you sent" else "Answers for the form") }
  items(job.answers) { AnswerText(it) }
}

/** What was picked for this application, with the file, the address and the page that go with it. */
private fun LazyListScope.resume(job: Job, jobs: JobsRepository, go: (NavKey) -> Unit) {
  val sent = job.submittedAt != null
  val cv = job.cv
  if (cv == null) {
    item { Hint(if (sent) "No resume was made here for this job." else "There is no resume for this job yet. Once the company is researched, an agent picks what fits it from your profile.", Modifier.padding(horizontal = 4.dp)) }
    return
  }
  item {
    PaddedCard {
      if (cv.headline.isNotBlank()) SelectionContainer { Text(cv.headline, style = MaterialTheme.typography.titleMedium) }
      if (cv.email.isNotBlank()) Fact("Email on it", cv.email)
      if (cv.website.isNotBlank()) Column {
        Text("Website on it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OpenLink(cv.website)
      }
      if (!sent) when (cv.photo) {
        "yes" -> Fact("Photo", "Your photo is on it")
        "missing" -> {
          Fact("Photo", "It should have your photo, and there is none yet")
          SecondaryButton(onClick = { go(EditBasics) }) { Text("Add a photo") }
        }
      }
      if (sent && cv.pdf == null) Hint("No file was sent from here.")
      else CvFile(job.id, job.company, cv.pdf, cv.pdfLater) { jobs.refreshJob(job.id) }
      if (sent) Hint("What was sent is the file. Below is your profile as it is now.")
    }
  }
  if (cv.letter.isNotBlank()) {
    item { SectionHeading(if (cv.mail == null) "Cover letter" else "The email") }
    item {
      PaddedCard {
        cv.mail?.let { MailHead(it) }
        LetterToCopy(cv.letter, if (cv.mail == null) "letter" else "email")
      }
    }
  }
  cv.intro?.let {
    item { SectionHeading("Introduction") }
    item { PaddedCard { SelectionContainer { MarkedText(it.text) } } }
  }
  if (cv.entries.isNotEmpty()) item { SectionHeading("From your profile") }
  items(cv.entries) { e ->
    ItemCard(e.heading, onClick = { go(OpenEntry(e.id)) }, body = if (e.bullets.isEmpty()) null else ({
      Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        e.bullets.forEach { b ->
          Point { MarkedText(b.text) }
          if (b.author != BY_OWNER) LabelPill(bulletAuthor(b), tone = Tones.Amber)
        }
      }
    }))
  }
  if (cv.skillGroups.isNotEmpty()) {
    item { SectionHeading("Skills") }
    item { FactGroup(cv.skillGroups.map { g -> g.name to g.items.joinToString(", ") { it.name } }) }
  }
}

private const val LOOK_AGAIN_MS = 5_000L

/**
 * The file of a CV, to save for the form's upload, to look at or to hand to another app; or why there is none. While it is
 * being made, [refresh] is called until it is there: nobody has to leave the page and come back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CvFile(jobId: String, company: String, pdf: PdfInfo?, later: PdfLater?, refresh: suspend () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
  val context = LocalContext.current
  val server = LocalServer.current
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val name = cvName(rememberProfile()?.basics?.name.orEmpty(), company)
  var busy by remember { mutableStateOf(false) }

  fun fetch(failed: String = "The PDF can't be opened", use: suspend (Uri) -> Unit) {
    busy = true
    scope.launch {
      failure { use(Documents.file(context, "cv-${pdf!!.hash}", name) { server.cvFile(jobId) }) }?.let { undo.tell("$failed: $it", problem = true) }
      busy = false
    }
  }

  val soon = pdf == null && later?.soon == true
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(soon, lifecycle) {
    if (soon) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        delay(LOOK_AGAIN_MS)
        failure { refresh() }
      }
    }
  }

  if (pdf == null) Hint(if (!keepsFiles()) NO_FILES else later?.says ?: "There is no PDF yet.")
  else {
    Hint(if (busy) "Fetching the PDF…" else "PDF, ${sizeText(pdf.size)}")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SecondaryButton(
        enabled = !busy, icon = Icons.Outlined.Download,
        onClick = {
          fetch("Not saved") {
            Documents.download(context, it, name, PDF)
            undo.tell("Saved in Downloads as $name")
          }
        },
      ) { Text("Download the PDF") }
      SecondaryButton(enabled = !busy, onClick = { fetch { Documents.view(context, it, PDF) } }) { Text("Open the PDF") }
      SecondaryButton(enabled = !busy, onClick = { fetch { Documents.share(context, it, PDF) } }) { Text("Share the PDF") }
    }
  }
}

@Composable
private fun AnswerText(a: FormAnswer) = PaddedCard {
  Text(a.question, style = MaterialTheme.typography.titleSmall)
  SelectionContainer { Text(a.text) }
  when (a.author) {
    BY_OWNER -> Unit
    BY_BASICS -> Hint("Filled in from your profile")
    else -> LabelPill("Drafted by AI, not accepted by you yet", tone = Tones.Amber)
  }
}

private fun LazyListScope.origin(job: Job, go: (NavKey) -> Unit) {
  item { SectionHeading("Where it came from") }
  item {
    PaddedCard {
      Text(if (job.foundBy == BY_OWNER) "Added by you" else "Found by ${job.foundBy}", style = MaterialTheme.typography.titleSmall)
      Hint(momentText(job.createdAt, use24Hour()))
      if (job.source.isNotBlank()) Fact("Seen at", job.source)
      job.run?.let { run ->
        Fact("In the run", run.purpose)
        SecondaryButton(onClick = { go(OpenRun(run.id)) }) { Text("Open the run") }
      }
    }
  }
}

private fun LazyListScope.history(job: Job, all: String, onOpen: (Activity) -> Unit) {
  if (job.activity.isEmpty()) return
  item { SectionHeading("What happened") }
  items(job.activity, key = { "activity:${it.id}" }) { ActivityCard(it, onOpen) }
  if (job.activity.size >= HISTORY) item { Hint("These are the latest. Everything is in $all.", Modifier.padding(horizontal = 4.dp)) }
}

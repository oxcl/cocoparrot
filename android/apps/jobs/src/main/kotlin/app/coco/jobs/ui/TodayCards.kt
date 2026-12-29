package app.coco.jobs.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.IconLine
import app.coco.core.ui.Inset
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.Tones
import app.coco.jobs.OpenAgents
import app.coco.jobs.OpenHistory
import app.coco.jobs.OpenJob
import app.coco.jobs.data.ANSWER_OFFER
import app.coco.jobs.data.Change
import app.coco.jobs.data.DEADLINE
import app.coco.jobs.data.Detail
import app.coco.jobs.data.Documents
import app.coco.jobs.data.Draft
import app.coco.jobs.data.DraftState
import app.coco.jobs.data.FOLLOW_UP
import app.coco.jobs.data.FormAnswer
import app.coco.jobs.data.JobRef
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.MailTo
import app.coco.jobs.data.Material
import app.coco.jobs.data.TodayItem
import app.coco.jobs.data.deadlineTitle
import app.coco.jobs.data.failure
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Text an agent may make this long is shown whole at once; of longer text there is a button to see the rest. */
private const val WHOLE = 800

/** What there is to do. The server counts days its way; what is left of them is for this phone to say. */
fun taskTitle(item: TodayItem): String = item.data.deadline?.takeIf { item.type == DEADLINE }?.let { deadlineTitle(LocalDate.parse(it), LocalDate.now()) } ?: item.title

/** A to-do in the list: what kind of thing it is, what is needed and for which job. A tap opens its page (ui/TaskScreen.kt). */
@Composable
fun TodoCard(item: TodayItem, onOpen: () -> Unit) {
  val writes = item.type == REWRITE || item.type == ANSWER || item.type == MESSAGE
  val begun = writes && LocalDrafts.current.forItem(item.id).collectState().unsaved
  ItemCard(
    title = taskTitle(item),
    onClick = onOpen,
    above = { LabelPill(itemType(item.type), tone = itemTone(item.type)) },
    body = {
      About(item)
      if (begun) LabelPill("What you wrote so far is kept.", tone = Tones.Blue)
    },
  )
}

/** Everything needed to do [item]. */
@Composable
fun ColumnScope.TaskBody(item: TodayItem) = when (item.type) {
  REWRITE -> Rewriting(item)
  ANSWER -> Answering(item)
  SUBMIT -> if (item.data.mail != null) Mailing(item, item.data.mail) else Submitting(item)
  MESSAGE -> Messaging(item)
  DEADLINE -> Deadline(item)
  ANSWER_OFFER -> {
    Text("Once you have answered them, say what you said. The job is closed then.")
    Buttons {
      Doing(item, "accept", "I accepted", "Congratulations! The job is closed")
      Doing(item, "decline", "I declined", "Closed")
    }
  }
  FOLLOW_UP -> {
    item.data.submittedAt?.let { if (!assisted()) Fact("Applied", bothDates(dayIso(it))) else Fact("Submitted", momentText(it, use24Hour())) }
    item.data.contacts.forEach { Inset("Person there") { ContactFacts(it) } }
    Done(item, "I followed up")
    Buttons {
      Doing(item, "later", "Remind me in a week", "You are reminded in a week")
      NotNeeded(item)
    }
  }
  PREPARE -> {
    Text("Everything about the job, the company and its people, and what you sent them, is on the job's page.")
    Done(item, "I'm prepared")
  }
  else -> Unit
}

/** The job an item is about and, below it, why it is there (or all that happened). */
@Composable
private fun About(item: TodayItem) {
  item.job?.let { IconLine(Icons.Outlined.WorkOutline, jobAndCompany(it), description = "Job") }
  itemText(item)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Something that happened. It is all there to read, so it needs no opening: a tap leads to what it is about. */
@Composable
fun UpdateCard(item: TodayItem, go: (NavKey) -> Unit) {
  val undo = LocalUndo.current
  val repo = LocalData.current.today
  ItemCard(
    title = item.title,
    time = dayText(item.createdAt),
    onClick = { go(item.job?.let { OpenJob(it.id) } ?: if (item.type == FAILED) OpenHistory else OpenAgents) },
    above = { LabelPill(itemType(item.type), tone = itemTone(item.type)) },
    body = { About(item) },
    expansion = {
      Buttons {
        if (item.type == FAILED) PrimaryButton(onClick = { undo.each(listOf("retry"), "Started again. An agent takes it up next", NOT_DONE) { repo.act(item, it) } }) { Text("Try again") }
        SecondaryButton(onClick = { undo.each(listOf("done"), null, NOT_DONE) { repo.act(item, it) } }) { Text("Got it") }
      }
    },
  )
}

private const val NOT_DONE = "Not done"

// ---------------------------------------------------------------- By type

/** The draft, what it rests on, and room for the owner's words right below, so both stay in view while they write. */
@Composable
private fun ColumnScope.Rewriting(item: TodayItem) {
  val server = LocalServer.current
  val repo = LocalData.current.today
  val undo = LocalUndo.current
  val answer = item.data.kind == "answer"
  item.data.draft?.let { draft -> Inset("The draft", tone = Tones.Blue) { SelectionContainer { Text(draft) } } }
  if (item.data.sources.isNotEmpty()) Inset("What it rests on") { item.data.sources.forEach { SourceText(it) } }
  OwnWords(
    item, "In your words", "Save my words", "Saved in your words", send = { server.rewrite(item, it) },
    also = { if (answer) SecondaryButton(onClick = { undo.each(listOf("accept"), "Accepted as it is", NOT_DONE) { repo.act(item, it) } }) { Text("Accept it as it is") } },
  ) {
    TextButton(onClick = { undo.each(listOf("drop"), "Dropped", NOT_DONE) { repo.act(item, it) } }) {
      Text(if (answer) "Leave this answer out" else "Drop this line", color = MaterialTheme.colorScheme.error)
    }
  }
}

/** Someone to write to: the draft and room for the owner's words; once those are there, the text to copy and where to send it. */
@Composable
private fun ColumnScope.Messaging(item: TodayItem) {
  val server = LocalServer.current
  val written = LocalDrafts.current.forItem(item.id)
  val d = item.data
  var changing by rememberSaveable { mutableStateOf(false) }
  d.contact?.let { Inset("Whom to write to") { ContactFacts(it) } }
  if (d.words.isNotBlank() && !changing) {
    Inset("Your message", tone = Tones.Blue) {
      TextToCopy("Message", d.words, "Copy the message")
      Hint("${d.words.length} characters")
    }
    Reach(d.reach, d.words)
    Done(item, "I wrote to them")
    Buttons {
      SecondaryButton(onClick = { if (!written.state.value.unsaved) written.edit(d.words); changing = true }) { Text("Change it") }
      NotNeeded(item)
    }
    return
  }
  if (!d.draft.isNullOrBlank()) Inset("The draft", tone = Tones.Blue) { SelectionContainer { Text(d.draft) } }
  else if (d.drafting) Hint("A message is drafted for you next. You can also write your own now.")
  if (d.sources.isNotEmpty()) Inset("What it rests on") { d.sources.forEach { SourceText(it) } }
  OwnWords(
    item, "In your words", "Save my words", "Saved. Now send it to them", send = { server.writeMessage(item, it).also { changing = false } },
    also = { if (d.words.isNotBlank()) SecondaryButton(onClick = { written.drop(); changing = false }) { Text("Leave it as it was") } else Done(item, "I wrote to them already", main = false) },
  ) {
    NotNeeded(item)
  }
}

/** Opens where somebody can be written to: their page on the web, or a new mail to them with [words] in it. */
@Composable
private fun Reach(address: String, words: String) {
  val undo = LocalUndo.current
  val context = LocalContext.current
  val browser = LocalUriHandler.current
  if (address.isBlank()) return
  val mail = '@' in address && webAddress(address) != address
  SecondaryButton(
    onClick = { runCatching { if (mail) Documents.mail(context, address, "", words, null, "") else browser.openUri(address) }.onFailure { undo.tell("No app on this phone opens this address", problem = true) } },
    modifier = Modifier.fillMaxWidth(),
    icon = if (mail) Icons.Outlined.MailOutline else Icons.AutoMirrored.Outlined.OpenInNew,
  ) { Text(if (mail) "Write to $address" else "Open them on ${hostOf(address) ?: "the web"}") }
}

@Composable
private fun ColumnScope.Answering(item: TodayItem) {
  val server = LocalServer.current
  OwnWords(
    item, "Your answer", "Save the answer", "Answer saved", send = { server.answer(item, it) },
    below = { Hint("It is kept in your profile where it belongs, so nobody asks again.") }, also = { NotNeeded(item) },
  )
}

/** A job that can be applied to for only a little longer. */
@Composable
private fun Deadline(item: TodayItem) {
  val job = item.job ?: return
  var applying by rememberSaveable { mutableStateOf(false) }
  item.data.deadline?.let { Fact("Apply until", bothDates(it)) }
  item.data.url?.let { OpenOnItsSite(it) }
  PrimaryButton(onClick = { applying = true }, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Check) { Text("I applied") }
  Buttons {
    Doing(item, "dismiss", "I won't apply", "Closed")
  }
  if (applying) AppliedDialog(listOf(JobSummary(job.id, job.title, job.company, url = job.url))) { applying = false }
}

/** The page of the job, or of its form. */
@Composable
private fun OpenOnItsSite(address: String) {
  val undo = LocalUndo.current
  val browser = LocalUriHandler.current
  if (webAddress(address) == address) SecondaryButton(
    onClick = { runCatching { browser.openUri(address) }.onFailure { undo.tell("No app on this phone opens web addresses", problem = true) } },
    modifier = Modifier.fillMaxWidth(),
    icon = Icons.AutoMirrored.Outlined.OpenInNew,
  ) { Text("Open on ${hostOf(address) ?: "the web"}") }
}

@Composable
private fun Doing(item: TodayItem, action: String, label: String, done: String) {
  val undo = LocalUndo.current
  val repo = LocalData.current.today
  SecondaryButton(onClick = { undo.each(listOf(action), done, NOT_DONE) { repo.act(item, it) } }) { Text(label) }
}

@Composable
private fun ColumnScope.Submitting(item: TodayItem) {
  val repo = LocalData.current.today
  val job = item.job ?: return
  item.data.deadline?.let { Fact("Apply until", bothDates(it)) }
  val url = item.data.url?.takeIf { webAddress(it) == it }
  if (url != null) OpenOnItsSite(url)
  else Hint("The address of the form isn't known. Look where you saw the ad.")
  if (item.data.details.isNotEmpty()) Inset("Your details") { item.data.details.forEach { DetailToCopy(it) } }
  Inset("The CV") { CvFile(job.id, job.company, item.data.pdf, item.data.pdfLater) { repo.refresh() } }
  if (item.data.letter.isNotBlank()) Inset("Cover letter") { LetterToCopy(item.data.letter) }
  if (item.data.answers.isNotEmpty()) Text("Answers for the form", style = MaterialTheme.typography.titleSmall)
  item.data.answers.forEach { AnswerToCopy(it) }
  if (item.data.left.isNotEmpty()) Inset("Yours to answer in the form") {
    item.data.left.forEach { Text("${it.question} (${if (it.required) "required" else "optional"})") }
  }
  if (!item.data.formSeen) Hint("Nobody has read this form yet, so it may ask for more.")
  Submitted(item, job, "I submitted it")
}

/** An application by mail: all of it, written, and one button that hands it with the resume to the owner's mail app. */
@Composable
private fun ColumnScope.Mailing(item: TodayItem, mail: MailTo) {
  val context = LocalContext.current
  val server = LocalServer.current
  val undo = LocalUndo.current
  val repo = LocalData.current.today
  val scope = rememberCoroutineScope()
  val job = item.job ?: return
  val d = item.data
  val name = cvName(rememberProfile()?.basics?.name.orEmpty(), job.company)
  var busy by remember { mutableStateOf(false) }
  /** What is left then is to say that it went out. */
  var opened by rememberSaveable { mutableStateOf(false) }

  d.deadline?.let { Fact("Apply until", bothDates(it)) }
  Inset("The email", tone = Tones.Blue) {
    MailHead(mail)
    TextToCopy("The email", d.letter, "Copy the email")
  }
  Inset("Attached to it") { CvFile(job.id, job.company, d.pdf, d.pdfLater) { repo.refresh() } }
  val open = {
    busy = true
    scope.launch {
      val problem = failure {
        val file = d.pdf?.let { pdf -> Documents.file(context, "cv-${pdf.hash}", name) { server.cvFile(job.id) } }
        Documents.mail(context, mail.to, mail.subject, d.letter, file, PDF)
        opened = true
      }
      if (problem != null) undo.tell("Not opened: $problem", problem = true)
      busy = false
    }
    Unit
  }
  // Without the resume it would be half an application, unless this server makes no files at all.
  val ready = !busy && (d.pdf != null || !keepsFiles())
  Hint("Your mail app, such as Gmail, opens with the address, the subject, the text and the resume in place. Read it once more there and send it.")
  if (!opened) PrimaryButton(onClick = open, modifier = Modifier.fillMaxWidth(), enabled = ready, icon = Icons.Outlined.MailOutline) { Text("Open it in my mail app") }
  else SecondaryButton(onClick = open, modifier = Modifier.fillMaxWidth(), enabled = ready, icon = Icons.Outlined.MailOutline) { Text("Open it again") }
  Submitted(item, job, "I sent it", main = opened)
  d.url?.let { OpenOnItsSite(it) }
}

/** Where a mail goes and what is above it, each to copy. */
@Composable
fun MailHead(mail: MailTo) {
  if (mail.to.isBlank()) Hint("The address wasn't found. Look for it in the ad.") else DetailToCopy(Detail("To", mail.to))
  DetailToCopy(Detail("Subject", mail.subject))
}

/** Says that the application of [item] went out, after asking once. */
@Composable
private fun Submitted(item: TodayItem, job: JobRef, label: String, main: Boolean = true) {
  val repo = LocalData.current.today
  val undo = LocalUndo.current
  var asking by rememberSaveable { mutableStateOf(false) }
  if (main) PrimaryButton(onClick = { asking = true }, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Check) { Text(label) }
  else SecondaryButton(onClick = { asking = true }, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Check) { Text(label) }
  if (asking) SubmittedDialog(jobAndCompany(job), { asking = false }) {
    asking = false
    undo.each(listOf(item), "Marked as submitted", "Not changed") { repo.submitted(it) }
  }
}

// ---------------------------------------------------------------- Pieces

/** What is written so far. Collected at once: a text field shown an older text, even for a moment, loses what is typed. */
@Composable
private fun Draft.collectState(): DraftState = state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate).value

/**
 * What the owner writes for [item]. It is kept as it grows and stays until it is sent, also when the page is left or
 * the app is killed. [below] comes under the text, [also] and [links], for those who won't write it, under the button
 * that sends it.
 */
@Composable
private fun ColumnScope.OwnWords(
  item: TodayItem,
  label: String,
  save: String,
  saved: String,
  send: suspend (text: String) -> Change,
  below: @Composable () -> Unit = {},
  also: @Composable () -> Unit = {},
  links: @Composable () -> Unit = {},
) {
  val undo = LocalUndo.current
  val draft = LocalDrafts.current.forItem(item.id)
  val state = draft.collectState()
  LongText(state.text, draft::edit, label, enabled = !state.sending)
  Column { below() }
  PrimaryButton(
    modifier = Modifier.fillMaxWidth(),
    enabled = state.ready,
    onClick = { undo.each(listOf(draft), saved, "Not saved", undone = draft::restore) { it.send(send) } },
  ) { Text(save) }
  Buttons {
    also()
    links()
  }
}

/** A piece of material a draft rests on, with who added it. */
@Composable
private fun SourceText(m: Material) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
  var whole by rememberSaveable(m.id) { mutableStateOf(m.text.length <= WHOLE) }
  SelectionContainer { Text(if (whole) m.text else preview(m.text, WHOLE)) }
  Hint((listOf(materialAuthor(m)) + sourceLines(m)).joinToString("\n"))
  if (!whole) TextButton(onClick = { whole = true }) { Text("Show all of it") }
}

/** An answer as it goes into the form, with a button that copies it. */
@Composable
private fun AnswerToCopy(a: FormAnswer) = Inset(a.question) { TextToCopy(a.question, a.text, "Copy") }

/** With its length, because forms often take only so many characters. */
@Composable
fun LetterToCopy(text: String, what: String = "letter") = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
  TextToCopy("The $what", text, "Copy the $what")
  Hint("${text.length} characters")
}

@Composable
private fun TextToCopy(name: String, text: String, button: String) {
  val context = LocalContext.current
  SelectionContainer { Text(text) }
  SecondaryButton(onClick = { copy(context, name, text) }, icon = Icons.Outlined.ContentCopy) { Text(button) }
}

/** One short thing for one field of a form; a tap anywhere on it copies it. */
@Composable
private fun DetailToCopy(d: Detail) {
  val context = LocalContext.current
  Row(
    Modifier.fillMaxWidth().clickable(onClickLabel = "Copy") { copy(context, d.name, d.text) }.padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Text(d.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(d.text)
    }
    Icon(Icons.Outlined.ContentCopy, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

private fun copy(context: Context, name: String, text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, text))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }

@Composable
private fun Done(item: TodayItem, label: String, main: Boolean = true) {
  val undo = LocalUndo.current
  val repo = LocalData.current.today
  val act = { undo.each(listOf("done"), "Done", NOT_DONE) { repo.act(item, it) } }
  if (main) PrimaryButton(onClick = act, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Check) { Text(label) }
  else SecondaryButton(onClick = act, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
private fun NotNeeded(item: TodayItem) {
  val undo = LocalUndo.current
  val repo = LocalData.current.today
  SecondaryButton(onClick = { undo.each(listOf("dismiss"), "Not needed: noted", NOT_DONE) { repo.act(item, it) } }) { Text("Not needed") }
}

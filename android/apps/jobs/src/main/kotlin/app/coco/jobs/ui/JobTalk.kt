package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import app.coco.core.ui.BottomStrip
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.MessageComposer
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.Job
import app.coco.jobs.data.Note
import app.coco.jobs.data.failure
import app.coco.jobs.data.newId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val TALK_HINT =
  "Say what should be different on this resume or in an answer, what holds for every job like this one, or ask something. Coco does it and answers here.\n\nFor example: “Use a photo on resumes for jobs in Armenia.”"
private const val ASK_AGAIN_MS = 15_000L

/** What was said about a job, as a chat: the owner's messages, Coco's answers, and notes of other agents. A message opens to be changed or deleted. */
fun LazyListScope.talk(job: Job, sending: String?, onOpen: (Note) -> Unit) {
  if (job.notes.isEmpty() && sending == null) item { Hint(TALK_HINT, Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) }
  items(job.notes, key = { "note:${it.id}" }) { note ->
    val mine = note.addedBy == BY_OWNER
    Bubble(note.text, mine, (if (mine) "" else "${note.addedBy}, ") + momentText(note.createdAt, use24Hour())) { onOpen(note) }
  }
  if (sending != null) item(key = "sending") { Bubble(sending, mine = true, "Sending") }
  if (sending != null || job.notes.any { it.waiting }) item(key = "reading") { Hint("Coco is reading it…", Modifier.padding(horizontal = 4.dp)) }
}

/** One message, with what there is to say [about] it below. Without [onClick] its text can be selected. */
@Composable
fun Bubble(text: String, mine: Boolean, about: String, onClick: (() -> Unit)? = null) = Column(
  Modifier.fillMaxWidth().padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp),
  horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
  verticalArrangement = Arrangement.spacedBy(2.dp),
) {
  val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (mine) 18.dp else 6.dp, bottomEnd = if (mine) 6.dp else 18.dp)
  val color = if (mine) CocoTheme.colors.mine else CocoTheme.colors.quiet
  val onColor = if (mine) CocoTheme.colors.onMine else MaterialTheme.colorScheme.onSurface
  val words = @Composable { Text(text, Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) }
  if (onClick != null) Surface(onClick, Modifier.widthIn(max = 480.dp), shape = shape, color = color, contentColor = onColor, content = words)
  else Surface(Modifier.widthIn(max = 480.dp), shape, color, onColor) { SelectionContainer(content = words) }
  Text(about, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The field to write to Coco in. [onSending] hears what is on its way, and null once it is there; what didn't arrive is in the field again. */
@Composable
fun TalkComposer(job: Job, onSending: (String?) -> Unit) {
  val repo = LocalData.current.jobs
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var text by rememberSaveable(job.id) { mutableStateOf("") }
  /** Stays the same until it arrived, so that trying again doesn't say it twice. */
  var id by rememberSaveable(job.id) { mutableStateOf(newId()) }
  var busy by remember { mutableStateOf(false) }

  // Coco mostly answers at once. When the AI was away, the answer comes by itself later.
  val waiting = job.notes.any { it.waiting }
  LaunchedEffect(job.id, waiting) {
    while (waiting) {
      delay(ASK_AGAIN_MS)
      failure { repo.refreshJob(job.id) }
    }
  }

  BottomStrip(Modifier.imePadding()) {
    MessageComposer(text, { text = it }, "Tell Coco", onSend = {
      if (busy) return@MessageComposer
      val words = text.trim()
      busy = true
      text = ""
      onSending(words)
      scope.launch {
        val problem = failure {
          repo.addNote(job.id, id, words)
          id = newId()
        }
        // What was written meanwhile stays.
        if (problem == null) failure { repo.refreshJob(job.id) }
        else {
          text = listOf(words, text).filter { it.isNotBlank() }.joinToString("\n")
          undo.tell("Not sent: $problem", problem = true)
        }
        busy = false
        onSending(null)
      }
    })
  }
}

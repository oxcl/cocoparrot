package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.BottomStrip
import app.coco.core.ui.ItemCard
import app.coco.core.ui.MessageComposer
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.jobs.OpenJob
import app.coco.jobs.data.Activity
import app.coco.jobs.data.Change
import app.coco.jobs.data.Exchange
import app.coco.jobs.data.failure
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val CHAT_HINT = "Coco knows your jobs, what waits for you and your profile. Ask, or say what should be done. What Coco changes you can undo."

/** To begin with; a tap says it. */
internal val CHAT_IDEAS = listOf("What should I do next?", "How are my applications going?", "Which of my jobs fit me best, and why?", "Let's go through the open questions")

private const val WATCH_MS = 1_500L
/** Of what Coco did, before it is opened. */
private const val FEW = 4

/** The talk with Coco about everything: what was said, what Coco did with a way to take it back, and the jobs it is about. */
@Composable
fun ChatScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  val repo = LocalServer.current.chat
  val undo = LocalUndo.current
  val chat by repo.chat.collectAsStateWithLifecycle()
  val sending by repo.sending.collectAsStateWithLifecycle()
  val unsent by repo.unsent.collectAsStateWithLifecycle()
  var text by rememberSaveable { mutableStateOf("") }
  val list = rememberLazyListState()
  val error = rememberLoading(Unit) { repo.refresh() }

  val known = chat?.chat.orEmpty()
  // The server has it as soon as Coco begins, and says what it is at.
  val all = known + listOfNotNull(sending?.takeIf { s -> known.none { it.id == s.id } })
  val waiting = sending != null || all.any { it.reply == null }

  LaunchedEffect(waiting) {
    while (waiting) {
      delay(WATCH_MS)
      failure { repo.refresh() }
    }
  }
  // The latest question on top, so that a long answer is read from its beginning. Not again on coming back from a job.
  val latest = all.lastOrNull()?.let { "${it.id}:${it.reply != null}" }
  var shown by rememberSaveable { mutableStateOf<String?>(null) }
  LaunchedEffect(latest) {
    if (latest == null || latest == shown) return@LaunchedEffect
    shown = latest
    list.scrollToItem(all.dropLast(1).sumOf(::rowsOf))
  }
  LaunchedEffect(unsent) {
    val back = unsent ?: return@LaunchedEffect
    // What was written meanwhile stays.
    text = listOf(back.text, text).filter { it.isNotBlank() }.joinToString("\n")
    repo.takenBack()
    undo.tell("Not sent: ${back.why}", problem = true)
  }

  ListScreen(
    "Ask Coco", onBack, error, state = list,
    bottomBar = {
      BottomStrip(Modifier.imePadding()) {
        MessageComposer(text, { text = it }, "Ask or tell Coco", onSend = { if (text.isNotBlank() && !waiting && repo.send(text.trim())) text = "" })
      }
    },
  ) {
    if (all.isEmpty()) {
      item { Hint(CHAT_HINT, Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) }
      items(CHAT_IDEAS) { idea -> SecondaryButton({ repo.send(idea) }, Modifier.fillMaxWidth()) { Text(idea) } }
    }
    for (x in all) {
      item(key = "said:${x.id}") { Bubble(x.said, mine = true, momentText(x.createdAt, use24Hour())) }
      val reply = x.reply
      if (reply == null) item(key = "doing:${x.id}") { Hint(x.doing.ifBlank { "Coco is thinking" } + "…", Modifier.padding(horizontal = 4.dp)) }
      else item(key = "reply:${x.id}") { Bubble(reply, mine = false, "Coco") }
      if (x.did.isNotEmpty()) item(key = "did:${x.id}") { Did(x) }
      if (reply != null) items(x.jobs, key = { "job:${x.id}:${it.id}" }) { job ->
        ItemCard(job.title.ifBlank { "No title" }, { go(OpenJob(job.id)) }, snippet = listOf(job.company, statusLabel(job.status)).filter { it.isNotBlank() }.joinToString(", "))
      }
    }
  }
}

/** How many rows of the list it takes. */
private fun rowsOf(x: Exchange) = 2 + (if (x.did.isNotEmpty()) 1 else 0) + (if (x.reply != null) x.jobs.size else 0)

/** What Coco did, each with its way back, and one for all of it. */
@Composable
private fun Did(x: Exchange) {
  val repo = LocalServer.current.chat
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var open by rememberSaveable(x.id) { mutableStateOf(false) }
  val left = x.did.filter { it.canUndo }
  fun takeBack(some: List<Activity>) = undo.undo(Change(some.map { it.id }.reversed(), jobs = some.mapNotNull { it.jobId }.toSet()), after = { scope.launch { failure { repo.refresh() } } })
  PaddedCard {
    for (a in if (open) x.did else x.did.take(FEW)) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Column(Modifier.weight(1f)) {
        Text(a.summary, style = MaterialTheme.typography.bodyMedium)
        if (a.undoneAt != null) Text("Undone", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      if (a.canUndo) TextButton({ takeBack(listOf(a)) }) { Text("Undo") }
    }
    if (x.did.size > FEW) TextButton({ open = !open }) { Text(if (open) "Show fewer" else "Show all ${x.did.size}") }
    if (left.size > 1) SecondaryButton({ takeBack(left) }, compact = true) { Text("Undo all of it") }
  }
}

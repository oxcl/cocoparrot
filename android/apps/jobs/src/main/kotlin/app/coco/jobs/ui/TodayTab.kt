package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.cloud.CocoCloud
import app.coco.core.common.CocoApps
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SettingsNote
import app.coco.jobs.OpenTask
import app.coco.jobs.data.CocoAtWork
import app.coco.jobs.data.Today
import app.coco.jobs.data.TodayItem
import app.coco.jobs.data.failure
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An item of Today as it is, and as it was last once it is done; loaded when nothing is known yet (the app was killed). */
@Composable
fun rememberItem(id: String): TodayItem? {
  val repo = LocalData.current.today
  val state by repo.state.collectAsStateWithLifecycle()
  val item = rememberOpened(state.item(id))
  LaunchedEffect(id, item == null) { if (item == null) failure { repo.refresh() } }
  return item
}

/**
 * What needs the owner: what can't wait on top, then everything there is to do, then what happened. A tap opens an
 * item on a page of its own, with everything needed to do it. [onBack]: it lies over another screen (opened by a notification).
 * [onAsk] opens the talk with Coco. [above] comes before the items, [nothing] in place of them when there are none.
 */
@Composable
fun TodayTab(go: (NavKey) -> Unit, onBack: (() -> Unit)? = null, onAsk: () -> Unit, above: List<@Composable () -> Unit> = emptyList(), nothing: (@Composable () -> Unit)? = null) {
  val repo = LocalData.current.today
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val state by repo.state.collectAsStateWithLifecycle()
  val failed = rememberLoading(Unit) { repo.refresh() }
  var refreshing by remember { mutableStateOf(false) }
  // What Coco finishes comes in while the owner looks.
  val busy = state.shown?.coco?.busy == true
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(busy, owner) {
    if (busy) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        delay(WATCH_MS)
        failure { repo.refresh() }
      }
    }
  }

  CocoScaffold(
    topBar = {
      val count = state.shown?.let { it.top.size + it.todo.size } ?: 0
      CocoTopBar("Today", onBack, if (count > 0) "$count to do" else null, actions = { AskCoco(onAsk) })
    },
    snackbarHost = { undo.Host() },
  ) { padding ->
    val today = state.shown ?: return@CocoScaffold Waiting(failed, Modifier.padding(padding))
    val card: @Composable (TodayItem) -> Unit = { item -> TodoCard(item) { go(OpenTask(item.id)) } }
    CocoPagedList(
      today.todo,
      key = { it.id },
      modifier = Modifier.padding(padding),
      refreshing = refreshing,
      onRefresh = {
        scope.launch {
          refreshing = true
          failure { repo.refresh() }?.let { undo.tell("Not refreshed: $it", problem = true) }
          refreshing = false
        }
      },
      cards = true,
      emptyText = if (nothing != null) null else emptyText(today, assisted()),
      empty = nothing,
      header = {
        failed?.let { item(key = "offline") { Offline(it) } }
        items(above.size, key = { "above:$it" }) { above[it]() }
        items(today.top, key = { it.id }) { card(it) }
      },
      footer = {
        today.coco?.let { item(key = "coco") { AtWork(it) } }
        if (today.updates.isNotEmpty()) item(key = "updates") { SectionHeading("Updates") }
        items(today.updates, key = { it.id }) { UpdateCard(it, go) }
      },
    ) { card(it) }
  }
}

private const val WATCH_MS = 15_000L

/** The way to the talk about everything, at the top of Today and of Jobs. */
@Composable
fun AskCoco(onAsk: () -> Unit) = SecondaryButton(onAsk, Modifier.padding(end = 8.dp), icon = BY_COCO, compact = true) { Text("Ask Coco") }

/** What Coco is doing meanwhile. */
@Composable
private fun AtWork(coco: CocoAtWork) = Column {
  val context = LocalContext.current
  SectionHeading("Coco")
  Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val rests = coco.rests
    coco.doing.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (rests != null) Text("${restingWords(rests.why)}. Coco tries again at ${momentText(rests.until, use24Hour())}.", style = MaterialTheme.typography.bodyMedium)
    else if (!coco.busy) Text("Everything is done. New jobs are looked at as soon as they are saved.", style = MaterialTheme.typography.bodyMedium)
    if (rests?.why == AI_OFF) SecondaryButton({ CocoCloud(context.applicationContext).let { if (it.isHere()) it.open(context, CocoCloud.AI) else CocoApps.getCloud(context) } }, compact = true) { Text("Open the AI settings") }
    if (coco.left > 0) SettingsNote(if (coco.left == 1) "1 more thing to do after that" else "${coco.left} more things to do after that")
  }
}

private const val AI_OFF = "ai_off"

private fun restingWords(why: String): String = when (why) {
  "ai_used_up" -> "Your AI has reached its limit for now"
  AI_OFF -> "Your AI is turned off in Coco Cloud"
  else -> "Your AI doesn't answer right now"
}

/** Said in place of the to-dos when there are none. */
private fun emptyText(today: Today, assisted: Boolean): String? = when {
  today.top.isNotEmpty() -> null
  today.updates.isNotEmpty() -> "Nothing to do right now."
  !assisted -> "Nothing is due. What there is to follow up on or to prepare for will be here."
  else -> "Nothing to do. When there is something to write, to send or to answer, it will be here."
}

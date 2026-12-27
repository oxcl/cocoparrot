package app.coco.jobs.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SectionHeading
import app.coco.jobs.data.Today
import app.coco.jobs.data.TodayItem
import app.coco.jobs.data.failure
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
 * What needs the owner: what can't wait on top, then at most five to-dos at a time, then what happened. A tap opens an
 * item where it is, with everything needed to do it. [onBack]: it lies over another screen (opened by a notification).
 * [above] comes before the items, [nothing] in place of them when there are none.
 */
@Composable
fun TodayTab(go: (NavKey) -> Unit, onBack: (() -> Unit)? = null, above: List<@Composable () -> Unit> = emptyList(), nothing: (@Composable () -> Unit)? = null) {
  val repo = LocalData.current.today
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val state by repo.state.collectAsStateWithLifecycle()
  val list = rememberLazyListState()
  val failed = rememberLoading(Unit) { repo.refresh() }
  /** The to-do that is open; one at a time. */
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  var refreshing by remember { mutableStateOf(false) }
  var loadingMore by remember { mutableStateOf(false) }

  CocoScaffold(
    topBar = {
      val count = state.shown?.let { it.top.size + it.todo.size + it.remaining } ?: 0
      CocoTopBar("Today", onBack, if (count > 0) "$count to do" else null)
    },
    snackbarHost = { undo.Host() },
  ) { padding ->
    val today = state.shown ?: return@CocoScaffold Waiting(failed, Modifier.padding(padding))
    val toggle = { id: String ->
      open = if (open == id) null else id
      // The card that closes for it may have been above: what was opened is shown from its start.
      if (open != null) scope.launch {
        withFrameNanos {}
        val row = (if (failed == null) 0 else 1) + above.size + (today.top + today.todo).indexOfFirst { it.id == id }
        if (row < list.firstVisibleItemIndex || row == list.firstVisibleItemIndex && list.firstVisibleItemScrollOffset > 0) list.scrollToItem(row)
      }
    }
    val card: @Composable (TodayItem) -> Unit = { item -> TodoCard(item, open == item.id, { toggle(item.id) }, go) }
    CocoPagedList(
      today.todo,
      key = { it.id },
      modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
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
      state = list,
      header = {
        failed?.let { item(key = "offline") { Offline(it) } }
        items(above.size, key = { "above:$it" }) { above[it]() }
        items(today.top, key = { it.id }) { card(it) }
      },
      footer = {
        if (today.todo.isEmpty() && today.remaining > 0) item(key = "more") {
          PrimaryButton(
            // What is still being sent counts as open there: the next ones only come when it has arrived.
            enabled = !loadingMore && state.going.isEmpty(),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
              loadingMore = true
              scope.launch {
                failure { repo.more() }?.let { undo.tell("Not loaded: $it", problem = true) }
                loadingMore = false
              }
            },
          ) { Text(if (loadingMore) "Loading…" else moreLabel(today.remaining)) }
        }
        if (today.todo.isNotEmpty() && today.remaining > 0) item(key = "waiting") { Hint("${today.remaining} more after these.", Modifier.padding(horizontal = 4.dp)) }
        if (today.updates.isNotEmpty()) item(key = "updates") { SectionHeading("Updates") }
        items(today.updates, key = { it.id }) { UpdateCard(it, go) }
      },
    ) { card(it) }
  }
}

/** Said in place of the to-dos when there are none. */
private fun emptyText(today: Today, assisted: Boolean): String? = when {
  today.remaining > 0 -> "These are done."
  today.top.isNotEmpty() -> null
  today.updates.isNotEmpty() -> "Nothing to do right now."
  !assisted -> "Nothing is due. What there is to follow up on or to prepare for will be here."
  else -> "Nothing to do. When there is something to write, to send or to answer, it will be here, a few at a time."
}

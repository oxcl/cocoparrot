package app.coco.messenger.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.coco.core.items.CocoItem
import app.coco.core.ui.BottomTab
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.TabbedHome

const val MESSAGES = 0
private const val SEARCH = 1

/** The tabs of the home screen. */
private val TABS = listOf(BottomTab("Messages", Icons.AutoMirrored.Outlined.Chat), BottomTab("Search", Icons.Outlined.Search))

/**
 * The home screen's tab. Leaving the Search tab ends the search: a forgotten line or date chip would silently narrow the
 * next one.
 */
class HomeTab(private val get: () -> Int, private val set: (Int) -> Unit) {
  val shown get() = get()
  fun show(tab: Int) = set(tab)
}

@Composable
fun rememberHomeTab(): HomeTab {
  val search = viewModel<MessageSearchModel>()
  var tab by rememberSaveable { mutableIntStateOf(MESSAGES) }
  return remember(search) {
    HomeTab({ tab }) { next ->
      if (tab == SEARCH && next != SEARCH) search.clear()
      tab = next
    }
  }
}

/** The home screen, signed in or not: the [messages] and the search. The keyboard comes up when the Search tab is tapped. */
@Composable
fun MessengerHome(
  tab: HomeTab,
  selectionActions: List<SelectionAction>?,
  onOpenHit: (CocoItem) -> Unit,
  onSetUp: () -> Unit,
  messages: @Composable () -> Unit,
) {
  var typing by remember { mutableStateOf(false) }
  TabbedHome(TABS, tab.shown, tab::show, selectionActions, onTap = { typing = it == SEARCH }) { shown ->
    if (shown == MESSAGES) messages()
    else CocoScaffold(topBar = { SearchTopBar(typing) { typing = false } }) { padding -> SearchResults(onOpenHit, onSetUp, Modifier.padding(padding)) }
  }
}

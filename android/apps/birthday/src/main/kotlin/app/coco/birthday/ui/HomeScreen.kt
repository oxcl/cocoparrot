package app.coco.birthday.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.birthday.data.PersonDto
import app.coco.birthday.data.soonest
import app.coco.core.handover.CalendarReminders
import app.coco.core.ui.BottomTab
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.rememberListSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val STARRED = 1
private const val SETTINGS = 2

/** The three tabs: everyone, the starred people, the settings. A selection in a list puts its actions where the tabs are. */
@Composable
fun HomeScreen(onOpen: (PersonDto) -> Unit, onAdd: (starred: Boolean) -> Unit, onAccount: () -> Unit, onSync: () -> Unit) {
  val data = LocalData.current
  val scope = rememberCoroutineScope()
  val everyone by data.birthdays.people.collectAsStateWithLifecycle()
  var tab by rememberSaveable { mutableIntStateOf(0) }
  var error by remember { mutableStateOf<String?>(null) }
  var refreshing by remember { mutableStateOf(false) }
  var confirmDelete by remember { mutableStateOf<List<PersonDto>>(emptyList()) }
  var upcomingQuery by rememberSaveable { mutableStateOf("") }
  var starredQuery by rememberSaveable { mutableStateOf("") }

  suspend fun refresh() {
    error = try {
      data.birthdays.load()
      data.sync()
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      data.reason(e)
    }
  }
  // Dates move on every day: read again whenever the app comes back to the front.
  LifecycleResumeEffect(Unit) {
    val loading = scope.launch { refresh() }
    // Back from installing Calendar or from its settings, too.
    CalendarReminders.requestPublish()
    onPauseOrDispose { loading.cancel() }
  }

  val starred = remember(everyone) { everyone?.filter { it.starred } }
  // Both lists: while a swipe goes from one tab to the other they are on the screen together.
  val foundUpcoming = remember(everyone, upcomingQuery) { datesOf(everyone.orEmpty(), upcomingQuery) }
  val foundStarred = remember(starred, starredQuery) { datesOf(starred.orEmpty(), starredQuery) }
  // Selecting works on what the search shows.
  val found = if (tab == STARRED) foundStarred else foundUpcoming
  val ids = remember(found, tab) { if (tab == SETTINGS) emptyList() else found.mapNotNull { it.person.id }.distinct() }
  val selection = rememberListSelection(ids)
  val chosen = found.map { it.person }.distinct().filter { it.id!! in selection }

  fun star(targets: List<PersonDto>, starred: Boolean) {
    data.scope.launch { data.birthdays.setStarred(targets.filter { it.starred != starred }, starred) }
  }

  val allStarred = chosen.all { it.starred }
  val actions = if (!selection.active) null else listOf(
    selection.allAction(ids),
    SelectionAction(if (allStarred) "Unstar" else "Star", Icons.Outlined.StarBorder) {
      star(chosen, !allStarred)
      selection.clear()
    },
    SelectionAction("Delete", Icons.Outlined.Delete, danger = true) { confirmDelete = chosen },
  )

  val tabs = listOf(
    BottomTab("Upcoming", Icons.Outlined.CalendarToday, dot = everyone.orEmpty().any { it.soonest.daysAway == 0 }),
    BottomTab("Starred", Icons.Outlined.StarBorder),
    BottomTab("Settings", Icons.Outlined.Tune),
  )
  TabbedHome(tabs, tab, { tab = it; selection.clear() }, actions) { shown ->
    if (shown == SETTINGS) SettingsScreen(onAccount, onSync)
    else PeopleTab(
      dates = if (everyone == null) null else if (shown == STARRED) foundStarred else foundUpcoming,
      nobody = (if (shown == STARRED) starred else everyone).isNullOrEmpty(),
      starredOnly = shown == STARRED,
      query = if (shown == STARRED) starredQuery else upcomingQuery,
      onQueryChange = { if (shown == STARRED) starredQuery = it else upcomingQuery = it },
      error = error,
      refreshing = refreshing,
      onRefresh = {
        scope.launch {
          refreshing = true
          refresh()
          refreshing = false
        }
      },
      selection = selection,
      onOpen = onOpen,
      onStar = { star(listOf(it), !it.starred) },
      onAdd = { onAdd(shown == STARRED) },
      onShowEveryone = { tab = 0 },
    )
  }

  if (confirmDelete.isNotEmpty()) {
    val targets = confirmDelete
    ConfirmDelete(
      if (targets.size == 1) "Delete ${targets.single().name}?" else "Delete ${targets.size} people?",
      DELETE_TEXT,
      onDismiss = { confirmDelete = emptyList() },
    ) {
      selection.clear()
      data.scope.launch { data.birthdays.delete(targets) }
    }
  }
}

const val DELETE_TEXT = "Their dates, notes, planned presents and reminders go too. This can't be undone."

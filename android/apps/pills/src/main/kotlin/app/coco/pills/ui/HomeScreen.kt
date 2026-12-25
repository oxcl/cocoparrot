package app.coco.pills.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.handover.CalendarBanner
import app.coco.core.ui.BottomTab
import app.coco.core.ui.BrandTopBar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.ListHeading
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.TabAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.aboveBar
import app.coco.core.ui.rememberListSelection
import app.coco.pills.BuildConfig
import app.coco.pills.core.Pill

private val TABS = listOf(
  BottomTab("Today", Icons.Outlined.Today),
  BottomTab("Pills", Icons.Outlined.Medication),
  BottomTab("History", Icons.Outlined.History),
  BottomTab("Settings", Icons.Outlined.Settings),
)

private const val PILLS = 1

/** The three lists and the settings, with adding a pill in the middle. A selection of pills puts its actions where the tabs are. */
@Composable
fun HomeScreen(onOpenPill: (String) -> Unit, onAdd: () -> Unit, onAccount: () -> Unit) {
  var tab by rememberSaveable { mutableIntStateOf(0) }
  val repo = rememberRepo()
  val change = rememberChange()
  val pills = rememberSnapshot().pills
  val ids = remember(pills, tab) { if (tab == PILLS) pills.map { it.id } else emptyList() }
  val selection = rememberListSelection(ids)
  val chosen = pills.filter { it.id in selection }

  var confirmDelete by remember { mutableStateOf<List<Pill>>(emptyList()) }
  confirmDelete.takeIf { it.isNotEmpty() }?.let { targets ->
    val one = targets.singleOrNull()
    ConfirmDelete(
      if (one != null) "Delete ${one.name}?" else "Delete ${targets.size} pills?",
      "${if (one != null) "Its" else "Their"} doses and stock history are deleted too, on every device.",
      onDismiss = { confirmDelete = emptyList() },
    ) {
      change { targets.forEach { repo.deletePill(it.id) } }
      selection.clear()
    }
  }

  // With some of both selected, archiving is for those that aren't archived yet.
  val active = chosen.filter { it.isActive }
  fun archive(targets: List<Pill>, archived: Boolean) {
    change { targets.forEach { repo.setArchived(it.id, archived) } }
    selection.clear()
  }
  val actions = if (!selection.active) null else listOf(
    selection.allAction(ids),
    if (active.isNotEmpty()) SelectionAction("Archive", Icons.Outlined.Inventory2) { archive(active, true) }
    else SelectionAction("Bring back", Icons.Outlined.Unarchive) { archive(chosen, false) },
    SelectionAction("Delete", Icons.Outlined.Delete, danger = true) { confirmDelete = chosen },
  )

  TabbedHome(TABS, tab, { tab = it; selection.clear() }, actions, action = TabAction("Add a pill", Icons.Outlined.Add, onAdd)) { shown ->
    when (shown) {
      0 -> TodayScreen(onOpenPill)
      PILLS -> PillsScreen(selection, onOpenPill)
      2 -> HistoryScreen(onOpenPill)
      else -> SettingsScreen(onAccount)
    }
  }
}

/** Where a card stands in a [PillsTab], in line with the blocks of rows. */
val Block = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)

/** A tab with its [title] over blocks and cards, what keeps reminders from ringing first. While a [selection] is on, the bar on top is about it. */
@Composable
fun PillsTab(title: String, subtitle: String? = null, selection: ListSelection? = null, content: LazyListScope.() -> Unit) = CocoScaffold(
  topBar = { if (selection?.active == true) SelectionTopBar(selection) else BrandTopBar() },
) { padding ->
  LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = aboveBar(PaddingValues(bottom = 12.dp))) {
    item(key = "heading") { Box(Modifier.padding(bottom = 8.dp)) { ListHeading(title, subtitle = subtitle) } }
    item(key = "calendar") { CalendarBanner(Block, BuildConfig.CALENDAR_DOWNLOAD) }
    content()
  }
}

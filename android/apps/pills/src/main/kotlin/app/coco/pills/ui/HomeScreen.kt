package app.coco.pills.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import app.coco.core.handover.CalendarBanner
import app.coco.core.ui.BottomTab
import app.coco.core.ui.BrandTopBar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.ListHeading
import app.coco.core.ui.TabAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.aboveBar
import app.coco.pills.BuildConfig

private val TABS = listOf(
  BottomTab("Today", Icons.Outlined.Today),
  BottomTab("Pills", Icons.Outlined.Medication),
  BottomTab("History", Icons.Outlined.History),
  BottomTab("Settings", Icons.Outlined.Settings),
)

/** The three lists and the settings, with adding a pill in the middle. */
@Composable
fun HomeScreen(onOpenPill: (String) -> Unit, onAdd: () -> Unit, onAccount: () -> Unit) {
  var tab by rememberSaveable { mutableIntStateOf(0) }
  TabbedHome(TABS, tab, { tab = it }, action = TabAction("Add a pill", Icons.Outlined.Add, onAdd)) { shown ->
    when (shown) {
      0 -> TodayScreen(onOpenPill)
      1 -> PillsScreen(onOpenPill)
      2 -> HistoryScreen(onOpenPill)
      else -> SettingsScreen(onAccount)
    }
  }
}

/** Where a card stands in a [PillsTab], in line with the blocks of rows. */
val Block = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)

/** A tab with its [title] over blocks and cards, what keeps reminders from ringing first. */
@Composable
fun PillsTab(title: String, subtitle: String? = null, content: LazyListScope.() -> Unit) = CocoScaffold(topBar = { BrandTopBar() }) { padding ->
  LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = aboveBar(PaddingValues(bottom = 12.dp))) {
    item(key = "heading") { Box(Modifier.padding(bottom = 8.dp)) { ListHeading(title, subtitle = subtitle) } }
    item(key = "calendar") { CalendarBanner(Block, BuildConfig.CALENDAR_DOWNLOAD) }
    content()
  }
}

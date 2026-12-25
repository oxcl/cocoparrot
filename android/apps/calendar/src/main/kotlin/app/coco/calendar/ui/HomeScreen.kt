package app.coco.calendar.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CalendarViewDay
import androidx.compose.material.icons.outlined.CalendarViewWeek
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.core.Occurrence
import app.coco.core.ui.BottomTab
import app.coco.core.ui.TabAction
import app.coco.core.ui.TabbedHome
import kotlinx.coroutines.launch

private val TABS = listOf(
  BottomTab("Month", Icons.Outlined.CalendarMonth),
  BottomTab("Week", Icons.Outlined.CalendarViewWeek),
  BottomTab("Day", Icons.Outlined.CalendarViewDay),
  BottomTab("Agenda", Icons.Outlined.ViewAgenda),
)

/**
 * The tabs, with the button for a new event in their middle. They share [focus], the day being looked at. A swipe goes to the
 * next month, week or day, so it can't change the tab here.
 */
@Composable
fun HomeScreen(
  tab: Int,
  onTab: (Int) -> Unit,
  focus: Long,
  onFocus: (Long) -> Unit,
  onOpen: (Occurrence) -> Unit,
  onNew: (day: Long, minute: Int?) -> Unit,
  onSearch: () -> Unit,
  onSettings: () -> Unit,
) {
  val agenda = rememberAgenda()
  TabbedHome(TABS, tab, onTab, action = TabAction("New event", Icons.Outlined.Add) { onNew(focus, null) }, swipe = false) { shown ->
    when (shown) {
      0 -> MonthScreen(agenda, focus, onFocus, onOpen, onSearch, onSettings)
      1, 2 -> TimeGridScreen(agenda, shown == 1, focus, onFocus, onOpen, onNew, { onFocus(it); onTab(2) }, onSearch, onSettings)
      else -> AgendaScreen(agenda, focus, onFocus, onOpen, onSearch, onSettings)
    }
  }
  RejectedDialog()
}

/** Changes the server refused: its version is back on this phone, and the person should know. */
@Composable
private fun RejectedDialog() {
  val repo = rememberRepo()
  val scope = rememberCoroutineScope()
  val rejected by repo.rejected.collectAsStateWithLifecycle()
  if (rejected.isEmpty()) return
  val read: () -> Unit = { scope.launch { repo.clearRejected() } }
  AlertDialog(
    onDismissRequest = read,
    title = { Text("Some changes were not saved") },
    text = { Text(rejected.joinToString("\n") { it.error }) },
    confirmButton = { TextButton(onClick = read) { Text("OK") } },
  )
}

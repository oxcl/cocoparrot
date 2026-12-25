package app.coco.calendar.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.Occurrence
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.aboveBar
import app.coco.core.ui.rowGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val STEP = 60L
private const val PAST_LIMIT = 3 * 366L
private const val FUTURE_LIMIT = 5 * 366L

/** One line of the agenda: an event on a day, or none on a day that is free. */
private class AgendaRow(val day: Long, val occurrence: Occurrence?) {
  val key = if (occurrence == null) "free $day" else "$day ${occurrence.event.id} ${occurrence.start}"
}

private class AgendaList(val anchor: Long, val rows: List<AgendaRow>)

/** The days that have something, around [focus], on into the future and back into the past. Today is always there. */
@Composable
fun AgendaScreen(
  agenda: Agenda?,
  focus: Long,
  onFocus: (Long) -> Unit,
  onOpen: (Occurrence) -> Unit,
  onSearch: () -> Unit,
  onSettings: () -> Unit,
) {
  val now = rememberNow()
  val today = dayOf(now, agenda?.zone ?: java.time.ZoneId.systemDefault().id)
  var jumping by rememberSaveable { mutableStateOf(false) }
  var past by rememberSaveable { mutableLongStateOf(STEP / 2) }
  var future by rememberSaveable { mutableLongStateOf(STEP) }
  // The day last jumped to, so it is scrolled to once and no more.
  var shownFor by rememberSaveable { mutableStateOf<Long?>(null) }
  val list by produceState<AgendaList?>(null, agenda, focus, past, future, today) {
    val a = agenda ?: return@produceState
    value = withContext(Dispatchers.Default) {
      val days = a.days(focus - past..focus + future)
      val rows = ArrayList<AgendaRow>()
      for (day in (days.keys + today.takeIf { it in focus - past..focus + future } + focus).filterNotNull().sorted().distinct()) {
        days[day].orEmpty().ifEmpty { listOf(null) }.forEach { rows += AgendaRow(day, it) }
      }
      AgendaList(focus, rows)
    }
  }
  val state = rememberLazyListState()
  LaunchedEffect(list) {
    val l = list ?: return@LaunchedEffect
    if (shownFor == l.anchor) return@LaunchedEffect
    state.scrollToItem(l.rows.indexOfFirst { it.day >= l.anchor }.coerceAtLeast(0))
    shownFor = l.anchor
  }
  // Near an end, more of it is read. Rows are kept by key, so what is on screen stays put.
  LaunchedEffect(list) {
    val l = list ?: return@LaunchedEffect
    snapshotFlow { state.layoutInfo.visibleItemsInfo.let { (it.firstOrNull()?.index ?: -1) to (it.lastOrNull()?.index ?: -1) } }.collect { (first, last) ->
      if (first < 0 || shownFor != l.anchor) return@collect
      if (first < 5 && past < PAST_LIMIT) past += STEP
      if (last > l.rows.size - 5 && future < FUTURE_LIMIT) future += STEP
    }
  }
  val refresher = rememberRefresher()
  val g = gregorian(focus)
  val j = shamsi(focus)
  CocoScaffold(
    topBar = {
      CalendarTopBar(
        "${Cal.monthName(Calendar.Gregorian, g.m)} ${g.y}", "${Cal.monthName(Calendar.Jalali, j.m)} ${j.y}",
        onTitle = { jumping = true },
        onToday = {
          shownFor = null
          onFocus(today)
        },
        onSearch = onSearch, onSettings = onSettings,
        // Pulling its list down leads into the past, not to a refresh.
        onRefresh = refresher::start,
      )
    },
  ) { padding ->
    Refreshable(Modifier.padding(padding), refresher) {
      Column(Modifier.fillMaxSize()) {
        RingBanner()
        LazyColumn(state = state, contentPadding = aboveBar(PaddingValues(top = 4.dp))) {
          val rows = list?.rows ?: return@LazyColumn
          rowGroups(rows, key = { it.key }, group = { dayTitle(it.day, today) }) { row ->
            val o = row.occurrence
            if (o == null) NothingPlanned() else EventRow(o, agenda!!.zone, { onOpen(o) })
          }
        }
      }
    }
  }
  if (jumping) {
    JumpDialog(focus, onDismiss = { jumping = false }) {
      jumping = false
      shownFor = null
      onFocus(it)
    }
  }
}

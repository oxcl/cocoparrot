package app.coco.calendar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.barRow
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.LocalBarSpace
import app.coco.core.ui.aboveBar
import app.coco.core.ui.rowGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/** A pager that follows [page] and reports where a swipe left it. */
@Composable
fun rememberFollowingPager(page: Int, count: Int, onSettled: (Int) -> Unit): PagerState {
  val pager = rememberPagerState(page) { count }
  val report by rememberUpdatedState(onSettled)
  val wanted by rememberUpdatedState(page)
  LaunchedEffect(page) {
    if (pager.currentPage == page) return@LaunchedEffect
    if (kotlin.math.abs(pager.currentPage - page) > 2) pager.scrollToPage(page) else pager.animateScrollToPage(page)
  }
  LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.drop(1).collect { if (it != wanted) report(it) } }
  return pager
}

private fun monthIndex(day: Long) = gregorian(day).let { it.y * 12 + it.m - 1 }
private fun monthFirst(index: Int) = Cal.toDayNumber(Calendar.Gregorian, CalDate(index / 12, index % 12 + 1, 1))

/** The days of a month's grid: whole weeks, starting on [weekStart] (Monday = 0). */
private fun gridDays(index: Int, weekStart: Int): LongRange {
  val first = monthFirst(index)
  val start = first - Math.floorMod(Cal.weekday(first) - weekStart, 7)
  val weeks = (monthFirst(index + 1) - start + 6) / 7
  return start until start + weeks * 7
}

/** Swipeable months, and the events of the chosen day under the grid. */
@Composable
fun MonthScreen(
  agenda: Agenda?,
  focus: Long,
  onFocus: (Long) -> Unit,
  onOpen: (Occurrence) -> Unit,
  onSearch: () -> Unit,
  onSettings: () -> Unit,
) {
  val now = rememberNow()
  val zone = agenda?.zone ?: java.time.ZoneId.systemDefault().id
  val today = dayOf(now, zone)
  val weekStart = agenda?.snapshot?.settings?.weekStart?.day ?: 0
  var jumping by rememberSaveable { mutableStateOf(false) }
  val index = monthIndex(focus)
  val pager = rememberFollowingPager(index, 2400 * 12) { page ->
    onFocus(if (monthIndex(today) == page) today else monthFirst(page))
  }
  val last = monthFirst(index + 1) - 1
  CocoScaffold(
    topBar = {
      CalendarTopBar(
        rangeTitle(monthFirst(index), last, Calendar.Gregorian), rangeTitle(monthFirst(index), last, Calendar.Jalali),
        onTitle = { jumping = true }, onToday = { onFocus(today) }, onSearch = onSearch, onSettings = onSettings,
      )
    },
  ) { padding ->
    // The month stands above the bar; only the day's events go on behind it.
    val bar = LocalBarSpace.current
    Refreshable(Modifier.padding(padding)) {
      Column(Modifier.padding(bottom = bar).fillMaxSize()) {
        RingBanner()
        Column(Modifier.weight(1.7f).padding(horizontal = 10.dp).fillMaxWidth().clip(CocoTheme.cardShape).background(CocoTheme.colors.card)) {
          Row(Modifier.fillMaxWidth().background(CocoTheme.colors.strip).padding(vertical = 5.dp)) {
            for (i in 0..6) {
              val weekday = (weekStart + i) % 7
              Text(
                weekdayShort(weekday), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall,
                color = if (weekday >= 5) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
              )
            }
          }
          HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { page ->
            MonthGrid(agenda, page, weekStart, today, focus, onFocus)
          }
        }
        DayEvents(agenda, focus, today, onOpen, Modifier.weight(1f).reaching(bar))
      }
    }
  }
  if (jumping) JumpDialog(focus, onDismiss = { jumping = false }) { jumping = false; onFocus(it) }
}

@Composable
private fun MonthGrid(agenda: Agenda?, page: Int, weekStart: Int, today: Long, focus: Long, onFocus: (Long) -> Unit) {
  val days = remember(page, weekStart) { gridDays(page, weekStart) }
  val events by produceState<List<Occurrence>>(emptyList(), agenda, days) {
    value = withContext(Dispatchers.Default) { agenda?.days(days)?.values?.flatten()?.distinct() ?: emptyList() }
  }
  val weeks = ((days.last - days.first + 1) / 7).toInt()
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val rowHeight = maxHeight / weeks
    val columnWidth = maxWidth / 7
    Column {
      for (w in 0 until weeks) {
        val week = days.first + w * 7..days.first + w * 7 + 6
        // A week in which a Shamsi month starts has a second line, for its name.
        val named = week.any { shamsi(it).d == 1 }
        WeekRow(week, events, rowHeight, columnWidth, named, monthFirst(page), monthFirst(page + 1) - 1, today, focus, onFocus)
      }
    }
  }
}

@Composable
private fun WeekRow(
  week: LongRange,
  events: List<Occurrence>,
  height: androidx.compose.ui.unit.Dp,
  columnWidth: androidx.compose.ui.unit.Dp,
  named: Boolean,
  monthStart: Long,
  monthEnd: Long,
  today: Long,
  focus: Long,
  onFocus: (Long) -> Unit,
) {
  val scale = LocalDensity.current.fontScale
  val number = (20 * scale).dp
  val header = number + if (named) (13 * scale).dp else 0.dp
  val lane = (14 * scale).dp
  val lanes = ((height - header - 2.dp) / lane).toInt().coerceAtLeast(0)
  val row = remember(week, events, lanes) { barRow(week, events, lanes) }
  val outline = MaterialTheme.colorScheme.outlineVariant
  Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
    HorizontalDivider(color = outline)
    Row {
      for (day in week) {
        val inMonth = day in monthStart..monthEnd
        val g = gregorian(day)
        val j = shamsi(day)
        val count = events.count { day in it.firstDay..it.lastDay }
        val spoken = "${weekdayName(day)} ${Cal.format(Calendar.Gregorian, g)}, ${Cal.format(Calendar.Jalali, j)}" +
          (if (day == today) ", today" else "") + if (count > 0) ", $count events" else ""
        Box(
          Modifier.width(columnWidth).height(height)
            .background(if (day == focus) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable { onFocus(day) }
            .clearAndSetSemantics { contentDescription = spoken; selected = day == focus },
        ) {
          val muted = if (!inMonth) MaterialTheme.colorScheme.outline else if (isWeekend(day)) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
          Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.height(number), verticalAlignment = Alignment.CenterVertically) {
              Box(
                Modifier.size(number).clip(RoundedCornerShape(6.dp)).background(if (day == today) CocoTheme.colors.fill else androidx.compose.ui.graphics.Color.Transparent),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  g.d.toString(), fontSize = 14.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold,
                  color = if (day == today) CocoTheme.colors.onFill else muted,
                )
              }
              Text(
                j.d.toString(), Modifier.padding(start = 2.dp), fontSize = 11.sp, lineHeight = 11.sp,
                color = if (inMonth) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
              )
            }
            if (named && j.d == 1) {
              BasicText(
                Cal.monthName(Calendar.Jalali, j.m),
                Modifier.fillMaxWidth().padding(horizontal = 1.dp),
                style = TextStyle(color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 10.sp, stepSize = 0.5.sp),
              )
            }
          }
        }
      }
    }
    for (bar in row.bars) {
      EventBar(
        bar.occurrence,
        Modifier.offset(x = columnWidth * bar.from, y = header + lane * bar.lane).width(columnWidth * (bar.to - bar.from + 1)).height(lane),
      )
    }
    row.more.forEachIndexed { column, more ->
      if (more > 0) {
        Text(
          "+$more", Modifier.offset(x = columnWidth * column, y = header + lane * (lanes - 1).coerceAtLeast(0)).width(columnWidth),
          textAlign = TextAlign.Center, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold,
        )
      }
    }
  }
}

/** A small coloured bar with as much of the title as fits. */
@Composable
fun EventBar(o: Occurrence, modifier: Modifier = Modifier) {
  Box(modifier.padding(horizontal = 1.dp, vertical = 0.5.dp).clip(RoundedCornerShape(3.dp)).background(tint(o.color)).clearAndSetSemantics {}) {
    Box(Modifier.width(2.5.dp).fillMaxSize().background(colorOf(o.color)))
    Text(
      shownTitle(o), Modifier.fillMaxWidth().padding(start = 4.dp, end = 1.dp),
      fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1, softWrap = false,
    )
  }
}

/** Drawn [below] further down than the room it takes. */
private fun Modifier.reaching(below: Dp) = layout { measurable, constraints ->
  val more = below.roundToPx()
  val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + more, maxHeight = constraints.maxHeight + more))
  // Placed from the top: a height other than the measured one would be centred.
  layout(placeable.width, placeable.height - more) { placeable.place(0, 0) }
}

/** The events of [day], as a block with its name. */
@Composable
private fun DayEvents(agenda: Agenda?, day: Long, today: Long, onOpen: (Occurrence) -> Unit, modifier: Modifier) {
  val events by produceState<List<Occurrence>?>(null, agenda, day) {
    value = agenda?.let { a -> withContext(Dispatchers.Default) { a.days(day..day)[day].orEmpty() } }
  }
  LazyColumn(modifier.fillMaxWidth(), contentPadding = aboveBar(PaddingValues(top = 10.dp))) {
    val shown: List<Occurrence?> = events?.ifEmpty { listOf(null) } ?: return@LazyColumn
    rowGroups(shown, key = { o -> if (o == null) "free" else "${o.event.id} ${o.start}" }, group = { dayTitle(day, today) }) { o ->
      if (o == null) NothingPlanned() else EventRow(o, agenda!!.zone, { onOpen(o) })
    }
  }
}

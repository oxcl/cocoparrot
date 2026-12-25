package app.coco.calendar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.DayMarks
import app.coco.calendar.core.EventText
import app.coco.calendar.core.Occurrence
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
  val events by produceState<Map<Long, List<Occurrence>>>(emptyMap(), agenda, days) {
    value = withContext(Dispatchers.Default) { agenda?.days(days).orEmpty() }
  }
  val weeks = ((days.last - days.first + 1) / 7).toInt()
  val month = monthFirst(page) until monthFirst(page + 1)
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val height = maxHeight / weeks
    Column {
      for (w in 0 until weeks) {
        val week = days.first + w * 7..days.first + w * 7 + 6
        // A week in which a Shamsi month starts has a second line, for its name.
        val named = week.any { shamsi(it).d == 1 }
        Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Row {
            for (day in week) DayBox(day, events[day].orEmpty(), agenda?.zone.orEmpty(), height, named, day in month, day == today, day == focus, Modifier.weight(1f)) { onFocus(day) }
          }
        }
      }
    }
  }
}

/** A day: its two dates, and what makes it another day than the rest ([DayMarks]). Everything on it is listed below the month. */
@Composable
private fun DayBox(day: Long, events: List<Occurrence>, zone: String, height: Dp, named: Boolean, inMonth: Boolean, isToday: Boolean, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val scale = LocalDensity.current.fontScale
  val number = (20 * scale).dp
  val name = (13 * scale).dp
  // In a low box what is on the day goes before the month's name, which the title has too.
  val showsName = named && height - number - name >= CIRCLE + 4.dp
  val header = number + if (showsName) name else 0.dp
  val room = height - header - 4.dp
  val circle = minOf(CIRCLE, room - 1.dp).coerceAtLeast(12.dp)
  val line = (15 * scale).dp
  val small = (12 * scale).dp
  val g = gregorian(day)
  val j = shamsi(day)
  val all = remember(day, events) { DayMarks.of(day, events) }
  val marks = remember(all, room, scale) { all.fit(room.value, (circle + 3.dp).value, line.value, small.value) }
  val spoken = listOfNotNull(
    "${weekdayName(day)} ${Cal.format(Calendar.Gregorian, g)}", Cal.format(Calendar.Jalali, j), "today".takeIf { isToday },
    *all.icons.map { it.title }.toTypedArray(), *all.named.map { it.mark.spoken }.toTypedArray(), "${events.size} events".takeIf { events.isNotEmpty() },
  ).joinToString(", ")
  val scheme = MaterialTheme.colorScheme
  Column(
    modifier.height(height).background(if (selected) scheme.primaryContainer else Color.Transparent).clickable(onClick = onClick)
      .clearAndSetSemantics { contentDescription = spoken; this.selected = selected }.padding(horizontal = 1.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(Modifier.height(number), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(number).clip(RoundedCornerShape(6.dp)).background(if (isToday) CocoTheme.colors.fill else Color.Transparent), contentAlignment = Alignment.Center) {
        Text(
          g.d.toString(), fontSize = 14.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold,
          color = if (isToday) CocoTheme.colors.onFill else if (!inMonth) scheme.outline else if (isWeekend(day)) scheme.onSurfaceVariant else scheme.onSurface,
        )
      }
      Text(j.d.toString(), Modifier.padding(start = 2.dp), fontSize = 11.sp, lineHeight = 11.sp, color = if (inMonth) scheme.primary else scheme.outline)
    }
    if (showsName) Box(Modifier.height(name)) {
      if (j.d == 1) BasicText(
        Cal.monthName(Calendar.Jalali, j.m),
        Modifier.fillMaxWidth(),
        style = TextStyle(color = scheme.primary, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 10.sp, stepSize = 0.5.sp),
      )
    }
    Column(Modifier.padding(top = 2.dp).alpha(if (inMonth) 1f else 0.45f), horizontalAlignment = Alignment.CenterHorizontally) {
      val more = @Composable { Text("+${marks.more}", Modifier.wrapContentHeight(unbounded = true), fontSize = 10.sp, lineHeight = 12.sp, color = scheme.onSurfaceVariant) }
      if (marks.icons.isNotEmpty()) Row(Modifier.padding(bottom = 3.dp).height(circle), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
        marks.icons.forEach { MarkCircle(it, circle) }
        if (marks.more > 0) more()
      }
      val use24 = use24Hour()
      for ((mark, at) in marks.named) {
        Row(Modifier.height(line), Arrangement.spacedBy(1.dp), Alignment.CenterVertically) {
          MarkImage(mark.icon, 13.dp)
          // As much of the name as fits: the icon says what it is, the list below the rest.
          OneLine(AnnotatedString(mark.label), LocalTextStyle.current.copy(fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.sp), Modifier.weight(1f, fill = false))
        }
        if (at != null && marks.times) Text(EventText.clock(at, zone, use24), Modifier.height(small), fontSize = 10.sp, lineHeight = 12.sp, color = scheme.onSurfaceVariant)
      }
      if (marks.icons.isEmpty() && marks.more > 0) more()
    }
  }
}

private val CIRCLE = 22.dp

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

package app.coco.calendar.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.calendar.core.Agenda
import app.coco.calendar.core.EventText
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.barRow
import app.coco.calendar.core.isBanner
import app.coco.calendar.core.minutesOn
import app.coco.calendar.core.slots
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Zones
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.LocalBarSpace
import app.coco.core.ui.timeOfDay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PAGES = 20_000
private const val MIDDLE = PAGES / 2

/** How many days a week view can show and stay legible: seven, or three on a phone held upright. */
fun weekDays(widthDp: Float): Int = if (widthDp >= 600) 7 else 3

/**
 * The hour grid of a day or a week: all-day events on top, overlapping events side by side, the current time, swiping to
 * the days before and after. A tap on a free slot starts an event there.
 */
@Composable
fun TimeGridScreen(
  agenda: Agenda?,
  week: Boolean,
  focus: Long,
  onFocus: (Long) -> Unit,
  onOpen: (Occurrence) -> Unit,
  onNew: (day: Long, minute: Int?) -> Unit,
  onDay: (Long) -> Unit,
  onSearch: () -> Unit,
  onSettings: () -> Unit,
) {
  val now = rememberNow()
  val zone = agenda?.zone ?: java.time.ZoneId.systemDefault().id
  val today = dayOf(now, zone)
  val weekStart = agenda?.snapshot?.settings?.weekStart?.day ?: 0
  var jumping by rememberSaveable { mutableStateOf(false) }
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val days = if (week) weekDays(maxWidth.value) else 1
    // Pages count from a fixed day: the start of its week for seven days.
    val anchor = remember(days, weekStart) { if (days == 7) today - Math.floorMod(Cal.weekday(today) - weekStart, 7) else today }
    fun pageOf(day: Long) = MIDDLE + Math.floorDiv(day - anchor, days.toLong()).toInt()
    fun firstOf(page: Int) = anchor + (page - MIDDLE).toLong() * days
    val page = pageOf(focus)
    val pager = rememberFollowingPager(page, PAGES) { p -> onFocus(if (pageOf(today) == p) today else firstOf(p)) }
    val first = firstOf(page)
    val density = LocalDensity.current
    val hour = (56 * density.fontScale.coerceAtLeast(1f)).dp
    // The morning, or an hour before now when today is on screen.
    val startHour = if (today in first until first + days) (Math.floorMod(Zones.wallMinutes(Zones.toLocal(now, zone)), 1440L) / 60 - 1).coerceIn(0, 18).toInt() else 7
    val scroll = rememberScrollState(with(density) { (hour * startHour).roundToPx() })
    val gutter = (46 * density.fontScale).dp
    CocoScaffold(
      topBar = {
        CalendarTopBar(
          rangeTitle(first, first + days - 1, Calendar.Gregorian), rangeTitle(first, first + days - 1, Calendar.Jalali),
          onTitle = { jumping = true }, onToday = { onFocus(today) }, onSearch = onSearch, onSettings = onSettings,
        )
      },
    ) { padding ->
      Refreshable(Modifier.padding(padding)) {
        HorizontalPager(
          pager, Modifier.padding(horizontal = 10.dp).fillMaxSize().clip(CocoTheme.cardShape).background(CocoTheme.colors.card),
          beyondViewportPageCount = 1,
        ) { p ->
          TimePage(agenda, firstOf(p)..firstOf(p) + days - 1, today, now, hour, gutter, scroll, onOpen, onNew, if (days > 1) onDay else null)
        }
      }
    }
  }
  if (jumping) JumpDialog(focus, onDismiss = { jumping = false }) { jumping = false; onFocus(it) }
}

@Composable
private fun TimePage(
  agenda: Agenda?,
  days: LongRange,
  today: Long,
  now: Long,
  hour: Dp,
  gutter: Dp,
  scroll: ScrollState,
  onOpen: (Occurrence) -> Unit,
  onNew: (Long, Int?) -> Unit,
  onDay: ((Long) -> Unit)?,
) {
  val events by produceState<Map<Long, List<Occurrence>>>(emptyMap(), agenda, days.first, days.last) {
    value = withContext(Dispatchers.Default) { agenda?.days(days) ?: emptyMap() }
  }
  val count = (days.last - days.first + 1).toInt()
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val width = (maxWidth - gutter) / count
    Column {
      Row {
        Spacer(Modifier.width(gutter))
        for (day in days) DayHeader(day, day == today, Modifier.width(width).then(if (onDay != null) Modifier.clickable { onDay(day) } else Modifier))
      }
      Banners(days, events.values.flatten().filter { it.isBanner }.distinct(), gutter, width, onOpen)
      HorizontalDivider()
      Box(Modifier.weight(1f).verticalScroll(scroll).padding(bottom = LocalBarSpace.current)) {
        val zone = agenda?.zone ?: java.time.ZoneId.systemDefault().id
        Row(Modifier.fillMaxWidth().height(hour * 24)) {
          HourLabels(hour, gutter)
          for (day in days) {
            DayColumn(day, events[day].orEmpty().filterNot { it.isBanner }, zone, if (day == today) now else null, hour, width, onOpen) { onNew(day, it) }
          }
        }
      }
    }
  }
}

@Composable
private fun DayHeader(day: Long, isToday: Boolean, modifier: Modifier) {
  val g = gregorian(day)
  val j = shamsi(day)
  val spoken = "${weekdayName(day)} ${Cal.format(Calendar.Gregorian, g)}, ${Cal.format(Calendar.Jalali, j)}" + if (isToday) ", today" else ""
  Column(modifier.semantics(mergeDescendants = true) { contentDescription = spoken }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
      weekdayShort(Cal.weekday(day)), style = MaterialTheme.typography.labelMedium,
      color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val circle = (32 * LocalDensity.current.fontScale).dp
    Box(
      Modifier.size(circle).clip(MaterialTheme.shapes.small).background(if (isToday) CocoTheme.colors.fill else androidx.compose.ui.graphics.Color.Transparent),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        g.d.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        color = if (isToday) CocoTheme.colors.onFill else if (isWeekend(day)) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
      )
    }
    BasicText(
      "${j.d} ${Cal.monthName(Calendar.Jalali, j.m)}",
      Modifier.fillMaxWidth().padding(horizontal = 2.dp),
      style = TextStyle(color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center),
      maxLines = 1,
      autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
    )
  }
}

/** The all-day row: at most three lines until "+n" is tapped. */
@Composable
private fun Banners(days: LongRange, events: List<Occurrence>, gutter: Dp, width: Dp, onOpen: (Occurrence) -> Unit) {
  if (events.isEmpty()) return
  var all by rememberSaveable { mutableStateOf(false) }
  val row = remember(days, events, all) { barRow(days, events, if (all) events.size else 3) }
  val lane = (22 * LocalDensity.current.fontScale).dp
  val lines = maxOf((row.bars.maxOfOrNull { it.lane } ?: -1) + 1, if (row.more.any { it > 0 }) 3 else 0)
  Box(Modifier.fillMaxWidth().height(lane * lines + 2.dp)) {
    Text("All day", Modifier.width(gutter).padding(start = 4.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (bar in row.bars) {
      Box(
        Modifier.offset(x = gutter + width * bar.from, y = lane * bar.lane).width(width * (bar.to - bar.from + 1)).height(lane)
          .padding(1.dp).clip(RoundedCornerShape(4.dp)).background(tint(bar.occurrence.color)).clickable { onOpen(bar.occurrence) },
        contentAlignment = Alignment.CenterStart,
      ) {
        Text(shownTitle(bar.occurrence), Modifier.fillMaxWidth().padding(horizontal = 4.dp), fontSize = 12.sp, maxLines = 1, softWrap = false)
      }
    }
    row.more.forEachIndexed { column, more ->
      if (more > 0) {
        Text(
          "+$more more", Modifier.offset(x = gutter + width * column, y = lane * 2).width(width).height(lane).clickable { all = true },
          textAlign = TextAlign.Center, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        )
      }
    }
  }
}

@Composable
private fun HourLabels(hour: Dp, gutter: Dp) {
  val use24 = use24Hour()
  Box(Modifier.width(gutter).height(hour * 24)) {
    for (h in 1..23) {
      val text = if (use24) timeOfDay(h * 60, true) else "${(h + 11) % 12 + 1} ${if (h < 12) "AM" else "PM"}"
      Text(text, Modifier.offset(y = hour * h - 8.dp).fillMaxWidth().padding(end = 6.dp), textAlign = TextAlign.End, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun DayColumn(
  day: Long,
  events: List<Occurrence>,
  zone: String,
  now: Long?,
  hour: Dp,
  width: Dp,
  onOpen: (Occurrence) -> Unit,
  onSlot: (minute: Int) -> Unit,
) {
  val line = MaterialTheme.colorScheme.outlineVariant
  val accent = MaterialTheme.colorScheme.primary
  val times = remember(events, day, zone) { events.map { it.minutesOn(day, zone) } }
  val slots = remember(times) { slots(times) }
  Box(Modifier.width(width).height(hour * 24)) {
    Canvas(
      Modifier.fillMaxSize().pointerInput(day, hour) {
        detectTapGestures { onSlot((it.y / (hour.toPx() / 2)).toInt().coerceIn(0, 47) * 30) }
      },
    ) {
      for (h in 0..24) drawLine(line, Offset(0f, hour.toPx() * h), Offset(size.width, hour.toPx() * h), 1f)
      drawLine(line, Offset(0f, 0f), Offset(0f, size.height), 1f)
    }
    events.forEachIndexed { i, o ->
      val (start, end) = times[i]
      val slot = slots[i]
      val column = (width - 2.dp) / slot.columns
      EventBlock(
        o, zone,
        Modifier.offset(x = column * slot.column, y = hour * (start / 60f)).width(column * slot.span).height(hour * ((end - start) / 60f)),
      ) { onOpen(o) }
    }
    if (now != null) {
      val minute = Math.floorMod(Zones.wallMinutes(Zones.toLocal(now, zone)), 1440L)
      Box(Modifier.offset(y = hour * (minute / 60f) - 1.dp).fillMaxWidth().height(2.dp).background(accent))
      Box(Modifier.offset(x = (-4).dp, y = hour * (minute / 60f) - 5.dp).size(10.dp).clip(CircleShape).background(accent))
    }
  }
}

@Composable
internal fun EventBlock(o: Occurrence, zone: String, modifier: Modifier, onClick: () -> Unit) {
  val spoken = "${o.title.ifBlank { "(No title)" }}, ${EventText.times(o, zone, use24Hour())}"
  BoxWithConstraints(
    modifier.padding(start = 1.dp, top = 1.dp).clip(RoundedCornerShape(6.dp)).background(tint(o.color))
      .clickable(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = spoken },
  ) {
    Box(Modifier.width(3.dp).fillMaxSize().background(colorOf(o.color)))
    // A narrow block is all title, in smaller type.
    val narrow = maxWidth < 64.dp
    val start = if (narrow) 4.dp else 6.dp
    val end = if (narrow) 0.dp else 2.dp
    BlockText(
      title = o.title.ifBlank { "(No title)" },
      done = o.event.isDone,
      size = if (narrow) 10f else 12f,
      clock = if (narrow) null else EventText.clock(o.startAt, zone, use24Hour()),
      location = if (narrow) "" else o.event.location,
      width = maxWidth - start - end,
      height = maxHeight - 1.dp,
      modifier = Modifier.padding(start = start, end = end, top = 1.dp),
    )
  }
}

/**
 * What a block says, in whole lines only: it is a preview, the rest is one tap away. The title ends in "…" when it does
 * not all fit; the time and the place come below it if there is room.
 *
 * The title wraps between words only: the type gets smaller until the longest word fits [width], and a word that is still
 * too long at the smallest size gets one line.
 */
@Composable
private fun BlockText(title: String, done: Boolean, size: Float, clock: String?, location: String, width: Dp, height: Dp, modifier: Modifier) {
  val words = title.split(Regex("\\s+")).filter { it.isNotEmpty() }
  val style = LocalTextStyle.current.copy(fontSize = size.sp, fontWeight = FontWeight.SemiBold, textDecoration = if (done) TextDecoration.LineThrough else null)
  val small = LocalTextStyle.current.copy(fontSize = 11.sp, lineHeight = 14.sp)
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val room = with(density) { width.roundToPx() }.coerceAtLeast(0)
  var left = with(density) { height.roundToPx() }
  val longest = words.maxOfOrNull { measurer.measure(it, style, softWrap = false).size.width } ?: 0
  val fits = if (longest > room) (size * room / longest * 0.97f).coerceAtLeast(SMALLEST_TITLE) else size
  val shown = style.copy(fontSize = fits.sp, lineHeight = (fits * 1.25f).sp)
  fun layout(text: String, of: TextStyle) = measurer.measure(text, of, constraints = Constraints(maxWidth = room))
  Column(modifier) {
    if (longest * fits / size <= room) {
      val all = layout(title, shown)
      val lines = (0 until all.lineCount).count { all.getLineBottom(it) <= left }.coerceAtLeast(1)
      Text(title, style = shown, maxLines = lines, overflow = TextOverflow.Ellipsis)
      left = if (lines < all.lineCount) 0 else left - all.size.height
    } else {
      val line = measurer.measure(words.first(), shown, softWrap = false, maxLines = 1).size.height
      val lines = (left / line).coerceIn(1, words.size)
      words.take(lines).forEachIndexed { i, word ->
        Text(if (i == lines - 1 && lines < words.size) "$word…" else word, style = shown, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
      left = if (lines < words.size) 0 else left - lines * line
    }
    if (clock != null) {
      val needed = layout(clock, small).size.height
      if (needed <= left) {
        Text(clock, style = small)
        left -= needed
      } else {
        left = 0
      }
    }
    if (location.isNotBlank()) {
      val all = layout(location, small)
      val lines = (0 until all.lineCount).count { all.getLineBottom(it) <= left }
      if (lines > 0) Text(location, style = small, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
  }
}

private const val SMALLEST_TITLE = 8f

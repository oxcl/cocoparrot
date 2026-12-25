package app.coco.pills.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CocoListRow
import app.coco.pills.PillsApp
import app.coco.pills.core.Pill
import app.coco.pills.core.amountText
import app.coco.pills.data.PillsRepository
import app.coco.pills.data.Snapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A row about a pill or a dose, every one of its [lines] whole. */
@Composable
fun PillRow(
  title: AnnotatedString,
  lines: List<String>,
  onClick: (() -> Unit)? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  start: (@Composable () -> Unit)? = null,
  end: (@Composable () -> Unit)? = null,
  below: (@Composable () -> Unit)? = null,
) = CocoListRow(
  title, "", onClick,
  snippet = lines.takeIf { it.isNotEmpty() }?.let { AnnotatedString(it.joinToString("\n")) },
  selected = selected, onLongClick = onLongClick, wrap = true, start = start, end = end, below = below,
)

fun parseColor(hex: String): Color = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFF3A7BD5))

@Composable
fun PillBadge(pill: Pill, size: Dp = 42.dp) = PillBadge(pill.color, pill.icon, size)

/** The pill's emoji on a disc in a pale shade of its colour. */
@Composable
fun PillBadge(color: String, icon: String, size: Dp = 42.dp) =
  Box(Modifier.size(size).background(parseColor(color).copy(alpha = .28f), CircleShape), contentAlignment = Alignment.Center) {
    Text(icon, fontSize = with(LocalDensity.current) { (size * .48f).toSp() })
  }

/** "Vitamin D 1000 IU": the name, the strength quieter after it. */
@Composable
fun pillName(p: Pill): AnnotatedString = pillName(p.name, p.strength)

@Composable
fun pillName(name: String, strength: String): AnnotatedString = buildAnnotatedString {
  append(name)
  if (strength.isNotBlank()) withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Normal)) { append(" " + strength.replace(' ', '\u00A0')) }
}

/** "09:05", as the schedules write their times. */
fun timeText(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(CLOCK)

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** "23 December · 2 Dey": the day in both calendars; with the years when it isn't in the year of [now]. */
fun dayText(ms: Long, now: Long = System.currentTimeMillis()): String {
  val date = localDate(ms)
  val year = date.year != localDate(now).year
  val gregorian = CalDate(date.year, date.monthValue, date.dayOfMonth)
  // A line may break between the calendars, not inside a date.
  fun date(calendar: Calendar, day: CalDate) = Cal.format(calendar, day, year = year).replace(' ', '\u00A0')
  return date(Calendar.Gregorian, gregorian) + " · " + date(Calendar.Jalali, Cal.convert(gregorian, Calendar.Gregorian, Calendar.Jalali))
}

fun weekday(ms: Long): String = localDate(ms).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

/** "Today", "Yesterday" or "Tomorrow", else null. */
fun relativeDay(ms: Long, now: Long = System.currentTimeMillis()): String? = when (localDate(ms)) {
  localDate(now) -> "Today"
  localDate(now).plusDays(1) -> "Tomorrow"
  localDate(now).minusDays(1) -> "Yesterday"
  else -> null
}

/** "Today 20:00", "Tomorrow 08:00", else the date and time. */
fun whenText(ms: Long, now: Long = System.currentTimeMillis()): String = "${relativeDay(ms, now) ?: (dayText(ms, now) + ",")} ${timeText(ms)}"

private fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

fun doseText(p: Pill): String = amountText(p.doseAmount, p.doseUnit)

fun stockText(p: Pill, stock: Double): String = amountText(maxOf(0.0, stock), p.doseUnit)

fun app(context: Context) = context.applicationContext as PillsApp

/** The phone's data for the screens below: the app's ([PillsApp.repo]), or another in tests. */
val LocalRepository = staticCompositionLocalOf<PillsRepository> { error("No repository provided") }

@Composable
fun rememberRepo(): PillsRepository = LocalRepository.current

/** Everything the screens show, as it is now. */
@Composable
fun rememberSnapshot(): Snapshot {
  val snap by rememberRepo().state.collectAsStateWithLifecycle()
  return snap
}

/** Makes a change to the phone's data away from the main thread, also when the screen is left right after. The app syncs it. */
@Composable
fun rememberChange(): (() -> Unit) -> Unit {
  val scope = rememberCoroutineScope()
  return { change -> scope.launch(Dispatchers.IO + NonCancellable) { change() } }
}

/** What goes with [pills] that are deleted, for the question before it. */
fun deletedText(pills: Int, snap: Snapshot): String =
  "${if (pills == 1) "Its" else "Their"} doses and stock history are deleted too" + if (snap.owner != null) ", on every device." else "."

/** The time, moving on every half minute, so what is due keeps up. */
@Composable
fun rememberNow(): State<Long> {
  val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(30_000)
      now.longValue = System.currentTimeMillis()
    }
  }
  return now
}

package app.coco.core.alarm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.BrandName
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import java.util.Date
import kotlinx.coroutines.delay

/** Opens over the lock screen when a loud alarm rings: what is ringing, with its buttons. Closes when nothing rings any more. */
class CocoAlarmActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setShowWhenLocked(true)
    setTurnScreenOn(true)
    setContent { CocoTheme(CocoAlarms.app.brand) { CocoAlarmScreen(onDone = ::finish) } }
  }
}

/** The screen of [CocoAlarmActivity]: the clock on top, what is ringing at the bottom, within the thumb's reach. */
@Composable
fun CocoAlarmScreen(onDone: () -> Unit) {
  val ringing by CocoAlarms.ringing.collectAsStateWithLifecycle()
  // The list may be from before this alarm (or from no refresh at all): only an empty one looked up now means "done".
  var fresh by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    CocoAlarms.refresh()
    fresh = true
  }
  LaunchedEffect(fresh, ringing.isEmpty()) { if (fresh && ringing.isEmpty()) onDone() }

  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    LazyColumn(
      Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
      contentPadding = PaddingValues(bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
    ) {
      // What rings together may come from different apps.
      item { Clock(ringing.map { it.content.heading }.distinct().singleOrNull() ?: CocoAlarms.app.heading) }
      items(ringing, key = { it.due.key }) { RingingCard(it) }
    }
  }
}

@Composable
private fun Clock(heading: String) {
  val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(60_000 - System.currentTimeMillis() % 60_000)
      now.longValue = System.currentTimeMillis()
    }
  }
  Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BrandName()
    Text(timeText(now.longValue), style = MaterialTheme.typography.displayLarge.copy(fontSize = 72.sp, lineHeight = 80.sp), textAlign = TextAlign.Center)
    Text(heading, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
  }
}

@Composable
private fun RingingCard(r: RingingAlarm) {
  val c = r.content
  // Answering outlives this screen: it closes with the last answer.
  val answer = { a: AlarmAction -> CocoAlarms.requestAnswer(r.due.key, a.id); Unit }
  CocoCard(accent = true) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(Color(c.color)), contentAlignment = Alignment.Center) {
          val small = c.rungFor?.smallIcon
          when {
            c.emoji != null -> Text(c.emoji, fontSize = 24.sp)
            small != null -> Icon(small.asImageBitmap(), null, Modifier.size(24.dp), tint = Color.White)
            else -> Icon(painterResource(CocoAlarms.app.smallIcon), null, Modifier.size(24.dp), tint = Color.White)
          }
        }
        Column(Modifier.weight(1f)) {
          Text(c.title, style = MaterialTheme.typography.titleLarge)
          if (c.at != null) Text(timeText(c.at), style = MaterialTheme.typography.titleMedium)
          if (c.text.isNotBlank()) Text(c.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      val big = Modifier.heightIn(min = 60.dp)
      c.actions.firstOrNull()?.let { main -> PrimaryButton(onClick = { answer(main) }, modifier = big.fillMaxWidth()) { Label(main) } }
      Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CocoAlarms.buttons(c.actions, r.due).filter { it != c.actions.firstOrNull() }.forEach { a ->
          SecondaryButton(onClick = { answer(a) }, modifier = big.weight(1f).fillMaxHeight()) { Label(a) }
        }
      }
    }
  }
}

@Composable
private fun Label(a: AlarmAction) = Text(a.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)

/** The time as the phone writes it (12 or 24 hours). */
@Composable
private fun timeText(ms: Long): String = android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(Date(ms))

package app.coco.core.alarm

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.core.common.Xiaomi
import app.coco.core.ui.ActionBar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.Tones
import kotlinx.coroutines.launch

/** The guide through everything the phone must allow for alarms ([AlarmNeed]). The same page in every app. */
class AlarmSetupActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(CocoAlarms.app.brand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AlarmSetupScreen(onDone = ::finish) }
      }
    }
  }

  companion object {
    fun open(context: Context) = context.startActivity(Intent(context, AlarmSetupActivity::class.java))
  }
}

@Composable
internal fun AlarmSetupScreen(onDone: () -> Unit) {
  val context = LocalContext.current
  var missing by remember { mutableStateOf(AlarmNeed.missing(context)) }
  /** Whose setting was opened: only then can the person say that it is on. */
  var opened by remember { mutableStateOf(emptySet<AlarmNeed>()) }
  LifecycleResumeEffect(Unit) {
    missing = AlarmNeed.missing(context)
    onPauseOrDispose {}
  }
  FormScaffold("Make alarms ring", onDone, bottomBar = {
    ActionBar { PrimaryButton(onDone, Modifier.weight(1f)) { Text(if (missing.isEmpty()) "Done" else "Later") } }
  }) {
    if (missing.isEmpty()) SettingsNote("Your phone allows everything an alarm needs.")
    else SettingsNote("Phones hold apps back to save battery. Open each setting, change it, and come back here.")
    LateNotice()
    for (need in missing) SettingsSection(need.title) {
      SettingsNote(need.text)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton({ opened += need; need.open(context) }) { Text("Open the setting") }
        // The phone may not say, or not truly.
        if (need.xiaomi && need in opened) SecondaryButton({ need.confirm(context); missing = AlarmNeed.missing(context) }) { Text("It's on") }
      }
    }
    val allowed = AlarmNeed.entries.filter { it !in missing && (!it.xiaomi || Xiaomi.isMaker) }
    if (allowed.isNotEmpty()) SettingsSection("Already right") {
      for (need in allowed) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Check, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(need.title, style = MaterialTheme.typography.bodyLarge)
      }
    }
    SettingsSection("Test") { TryAlarm() }
  }
}

/** When the phone last let the app sleep past the time it was to wake. */
@Composable
private fun LateNotice() {
  val wake = rememberChecked { WakeLog.last(it) } ?: return
  if (!wake.late) return
  NoticeCard(
    "Your phone woke the app too late", tone = Tones.Red, icon = Icons.Outlined.Warning,
    text = "It was to look at its alarms at ${time(wake.due)}, and could only at ${time(wake.at)}. The phone was off, or it put the app to sleep.",
  )
}

@Composable
private fun time(ms: Long): String =
  DateUtils.formatDateTime(LocalContext.current, ms, DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(ms)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)

@Composable
private fun TryAlarm() {
  val scope = rememberCoroutineScope()
  var trying by remember { mutableStateOf(false) }
  SecondaryButton({ trying = true; scope.launch { CocoAlarms.tryOut() } }) { Text("Try a loud alarm") }
  SettingsNote(if (trying) "It rings in 10 seconds. Lock the phone or open another app to see it there." else "It is as loud as a real one.")
}

/** "Reminders on this phone" of a settings screen: whether they can ring, and the way to [AlarmSetupActivity]. */
@Composable
fun AlarmSettingsSection() {
  val context = LocalContext.current
  val missing = rememberChecked { AlarmNeed.missing(it) }
  val wake = rememberChecked { WakeLog.last(it) }
  SettingsSection("Reminders on this phone") {
    if (missing.isEmpty()) {
      Text("Your phone allows everything they need.", style = MaterialTheme.typography.titleMedium)
      SecondaryButton({ AlarmSetupActivity.open(context) }) { Text("Look at the settings") }
    } else AlarmBanner(loud = true)
    LateNotice()
    if (wake != null && !wake.late) SettingsNote("Last woken by the phone at ${time(wake.at)}, on time.")
    SettingsNote("Reminders are scheduled on the phone itself, so they ring without a connection.")
    TryAlarm()
  }
}

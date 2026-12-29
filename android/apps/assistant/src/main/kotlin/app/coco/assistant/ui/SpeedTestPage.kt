package app.coco.assistant.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.quick.KirinkiStore
import app.coco.assistant.quick.ModelState
import app.coco.assistant.quick.Side
import app.coco.assistant.quick.SpeedState
import app.coco.assistant.quick.SpeedTest
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow
import java.util.Locale

/** Says one sentence to Kirinki on the phone and to GPT Live at once, and shows how long each took. */
@Composable
fun SpeedTestPage(test: SpeedTest, model: KirinkiStore, onBack: () -> Unit) = SettingsScaffold(onBack, "Speed test") {
  val state by test.state.collectAsStateWithLifecycle()
  val here by model.state.collectAsStateWithLifecycle()
  if (here != ModelState.Here) {
    GetModel(here, model::load)
    return@SettingsScaffold
  }
  LifecycleResumeEffect(Unit) { onPauseOrDispose { test.stop() } }
  DisposableEffect(Unit) { onDispose { test.leave() } }
  var pressed by remember { mutableLongStateOf(0L) }
  // If the microphone had to be allowed first, that doesn't count.
  val start = rememberAccess(ForMicrophone) { SystemClock.elapsedRealtime().let { now -> test.start(if (now - pressed < 200) pressed else now) } }
  VoiceWaves(rememberWaves(if (state.running) test.levels else null), floor = 8.dp, Modifier.fillMaxWidth().height(72.dp))
  if (state.running) SecondaryButton(test::stop, Modifier.fillMaxWidth()) { Text("Stop") }
  else PrimaryButton({ pressed = SystemClock.elapsedRealtime(); start() }, Modifier.fillMaxWidth()) { Text("Press and talk") }
  SettingsNote(state.problem ?: "Press, and say one sentence in English right away. It stops by itself. \"Turn on the flashlight\" really does it.", error = state.problem != null)
  SideSection("On the phone", state.phone, state)
  SideSection("GPT Live", state.live, state)
  SwitchRow("Keep the phone's model loaded", state.warm, test::keep, note = "Off: it is loaded anew at every press, as when the app was closed.")
  SettingsSection("The phone's model") {
    SettingsNote("Kirinki-110M by Feanor Labs, after NVIDIA's Parakeet (CC BY 4.0). English only.")
    SecondaryButton({ test.leave(); model.remove() }, danger = true, enabled = !state.running) { Text("Remove it") }
  }
}

@Composable
private fun GetModel(state: ModelState, onLoad: () -> Unit) = SettingsSection("The phone's model") {
  SettingsNote("Kirinki-110M writes down English on the phone itself, without internet. Here you can feel how fast it is next to GPT Live.")
  when (state) {
    is ModelState.Loading -> {
      SettingsNote("Downloading, only once: ${state.percent}%")
      LinearProgressIndicator({ state.percent / 100f }, Modifier.fillMaxWidth())
    }
    ModelState.Preparing -> SettingsNote("Getting it ready for this phone…")
    else -> {
      if (state == ModelState.Failed) SettingsNote("That didn't work. Is there internet, and 400 MB of room?", error = true)
      PrimaryButton(onLoad, Modifier.fillMaxWidth()) { Text("Download it, 193 MB") }
    }
  }
}

@Composable
private fun SideSection(title: String, side: Side, all: SpeedState) = SettingsSection(title) {
  Text(side.text.ifEmpty { "…" }, style = MaterialTheme.typography.titleMedium)
  if (side.problem != null) SettingsNote(side.problem, error = true)
  SettingsNote(
    listOfNotNull(
      if (side.ready != null) "Ready ${seconds(side.ready)} after the press" else if (all.running && side.problem == null) "Getting ready…" else null,
      side.first?.let { "First word ${seconds(it)} after the press" + (all.began?.let { began -> ", ${seconds(it - began)} after you began" }.orEmpty()) },
      if (!all.running && side.last != null && all.ended != null) "Last word ${seconds(side.last - all.ended)} after you stopped" else null,
      if (side === all.phone && all.flashlight != null) "Flashlight switched ${seconds(all.flashlight)} after the press" else null,
    ).joinToString("\n"),
  )
}

/** The last word can be there before its sound has quite ended. */
private fun seconds(ms: Long) = String.format(Locale.US, "%.2f s", maxOf(ms, 0) / 1000f)

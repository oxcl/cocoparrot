package app.coco.assistant.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.VoiceState
import app.coco.assistant.voice.VoiceStore
import app.coco.assistant.voice.levelOf
import app.coco.assistant.voice.recordVoice
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import kotlinx.coroutines.CancellationException

private const val WHY = "Then the assistant can tell you from other people around, and only you can interrupt it. The recording never leaves this phone."

/** Records the user's voice: a page of its own, at the first start and from the settings. */
@Composable
fun RecordVoicePage(voice: VoiceStore, skip: String, onDone: () -> Unit) {
  var recording by rememberSaveable { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var done by remember { mutableFloatStateOf(0f) }
  val levels = remember { Levels() }
  val start = rememberAccess(ForMicrophone) {
    error = null
    done = 0f
    recording = true
  }
  if (recording) {
    LifecycleResumeEffect(Unit) { onPauseOrDispose { recording = false } }
    LaunchedEffect(Unit) {
      try {
        @SuppressLint("MissingPermission") // rememberAccess has seen to it
        val sound = recordVoice { share, piece ->
          done = share
          levels.user = levelOf(piece)
        }
        voice.save(sound)
        onDone()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e.message
      }
      recording = false
    }
  }
  PromptScreen(
    if (recording) "Just talk" else "Your voice",
    if (recording) "Say anything, in any language and as you usually do: what you did today, what you see around you. It stops by itself."
    else listOfNotNull(error, "Talk for a quarter of a minute so that the assistant knows your voice.", WHY).joinToString("\n\n"),
  ) {
    if (recording) {
      VoiceWaves(rememberWaves(levels), floor = 8.dp, Modifier.fillMaxWidth().height(96.dp))
      LinearProgressIndicator({ done }, Modifier.fillMaxWidth().padding(vertical = 12.dp))
      SecondaryButton({ recording = false }, Modifier.fillMaxWidth()) { Text("Cancel") }
    } else {
      PrimaryButton(start, Modifier.fillMaxWidth()) { Text("Record my voice") }
      SecondaryButton(onDone, Modifier.fillMaxWidth()) { Text(skip) }
    }
  }
}

/** Its part of the settings. */
@Composable
fun YourVoiceSection(voice: VoiceStore, onRecord: () -> Unit) {
  val state by voice.state.collectAsStateWithLifecycle()
  SettingsSection("Your voice") {
    when (val now = state) {
      VoiceState.None -> SettingsNote("Whoever speaks can interrupt the assistant. Record your voice, and only you can. The recording never leaves this phone.")
      is VoiceState.Loading -> SettingsNote("Getting what recognises it, 29 MB, only once: ${now.percent}%")
      VoiceState.Failed -> SettingsNote("What recognises it couldn't be downloaded.", error = true)
      VoiceState.Known -> SettingsNote("The assistant knows your voice.")
    }
    if (state == VoiceState.Failed) SecondaryButton(voice::load) { Text("Try again") }
    SecondaryButton(onRecord) { Text(if (state == VoiceState.None) "Record my voice" else "Record it again") }
    if (state != VoiceState.None) SecondaryButton(voice::remove, danger = true) { Text("Remove it") }
  }
}

package app.coco.assistant.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.data.Action
import app.coco.assistant.instant.Language
import app.coco.assistant.instant.Learned
import app.coco.assistant.instant.SpeechModels
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection

/** The commands that the phone understands by itself: whether it has what it needs for that, and what it has learned. */
@Composable
fun InstantSection(models: SpeechModels, learned: Learned) {
  val context = LocalContext.current
  val state by models.state.collectAsStateWithLifecycle()
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  // By itself only where it costs nothing.
  LaunchedEffect(account is AccountState.SignedIn) { if (account is AccountState.SignedIn && !isMetered(context)) models.get() }
  InstantCommands(state, learned.all.collectAsStateWithLifecycle().value, onGet = models::get, onForget = learned::forget)
}

@Composable
internal fun InstantCommands(state: SpeechModels.State, learned: Map<String, Action>, onGet: () -> Unit, onForget: (String) -> Unit) = SettingsSection("Instant commands") {
  val size = "${Language.entries.sumOf { it.bytes } / 1_000_000} MB"
  when (state) {
    SpeechModels.State.Ready -> SettingsNote("Say \"flashlight\", \"open the camera\", \"open\" and an app, or \"bye bye\", in English or Persian. Your phone does it at once, without the internet.")
    is SpeechModels.State.Fetching -> {
      Text("Getting them ready")
      LinearProgressIndicator({ state.part }, Modifier.fillMaxWidth())
      SettingsNote("$size, once. Keep the app open.")
    }
    else -> {
      Text(if (state == SpeechModels.State.Failed) "The download didn't work." else "They need a download of $size.")
      SettingsNote("Your phone can then turn on the flashlight or open the camera the moment you say it.")
      SecondaryButton(onGet) { Text(if (state == SpeechModels.State.Failed) "Try again" else "Download") }
    }
  }
  if (learned.isEmpty()) return@SettingsSection
  Text("Learned from you")
  for ((sentence, action) in learned) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    SettingsNote("\u2068$sentence\u2069: ${meaning(action)}", modifier = Modifier.weight(1f))
    IconButton({ onForget(sentence) }) { Icon(Icons.Outlined.Close, "Forget \u2068$sentence\u2069") }
  }
}

private fun meaning(action: Action) = when (action) {
  is Action.Flashlight -> if (action.on) "flashlight on" else "flashlight off"
  Action.ToggleFlashlight -> "flashlight on or off"
  is Action.Camera -> "camera"
  is Action.OpenApp -> "open ${action.name}"
  Action.Unlock, is Action.OnScreen -> "" // never learned
  is Action.Volume -> "volume ${action.percent}%"
  Action.Close -> "close Coco"
  is Action.Timer -> "timer"
}

private fun isMetered(context: Context) = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

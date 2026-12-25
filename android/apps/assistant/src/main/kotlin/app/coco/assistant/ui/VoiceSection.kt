package app.coco.assistant.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.coco.assistant.data.AssistantSettings
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/** What Coco hears and who it is. Every change is kept at once. */
@Composable
fun VoiceSection(settings: AssistantSettings) {
  var prompt by remember { mutableStateOf(settings.prompt) }
  var near by remember { mutableStateOf(settings.onlyNear) }
  SettingsSection("Voice and character") {
    CocoTextField(
      prompt,
      { prompt = it.take(AssistantSettings.MAX_PROMPT); settings.prompt = prompt },
      Modifier.fillMaxWidth(),
      label = { Text("Who Coco should be") },
      placeholder = { Text("For example: You are Fred, a grumpy pirate.") },
      minLines = 3,
    )
    SwitchRow(
      "Ignore voices around me",
      near,
      { near = it; settings.onlyNear = it },
      note = "Coco hears only who talks close to the phone. Turn it off if it misses your words, for example when you talk from across the room.",
    )
    SettingsNote("Leave the text empty for the usual Coco. It speaks with this phone's own voice, which you choose in the phone's settings under \"Text-to-speech\".")
  }
}

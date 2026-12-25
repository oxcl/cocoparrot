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
import app.coco.core.ui.MenuField
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.SwitchRow

/** How Coco sounds and who it is. Every change is kept at once. */
@Composable
fun VoiceSection(settings: AssistantSettings) {
  var voice by remember { mutableStateOf(settings.voice) }
  var prompt by remember { mutableStateOf(settings.prompt) }
  var simple by remember { mutableStateOf(settings.alwaysSimple) }
  var near by remember { mutableStateOf(settings.onlyNear) }
  SettingsSection("Voice and character") {
    MenuField(
      listOf(null) + AssistantSettings.VOICES,
      voice,
      { voice = it; settings.voice = it },
      name = { it?.replaceFirstChar(Char::uppercase) ?: USUAL },
      placeholder = USUAL,
      label = "Voice",
    )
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
    SwitchRow(
      "Always use the simple voice",
      simple,
      { simple = it; settings.alwaysSimple = it },
      note = "Saves your ChatGPT voice time: slower, takes turns, and speaks with this phone's own voice. Coco also switches to it by itself when the voice limit is reached.",
    )
    SettingsNote("Used from the next conversation on. Leave the text empty for the usual Coco.")
  }
}

private const val USUAL = "Usual voice"

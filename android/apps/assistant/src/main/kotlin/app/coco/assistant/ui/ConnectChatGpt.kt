package app.coco.assistant.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.LoginState
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import kotlinx.coroutines.launch

private const val WHY = "The assistant thinks and speaks with OpenAI's GPT Live, on your own ChatGPT plan."

/** Its page at the first start. */
@Composable
fun ConnectChatGptStep(chatGpt: ChatGpt, onNext: () -> Unit) {
  val state by chatGpt.state.collectAsStateWithLifecycle()
  LaunchedEffect(state) { if (state == LoginState.In) onNext() }
  val now = state
  PromptScreen(
    if (now is LoginState.Waiting && now.code != null) now.code else "Connect ChatGPT",
    when (now) {
      is LoginState.Waiting -> if (now.code == null) "Asking ChatGPT for a code…" else HOW
      is LoginState.Out -> listOfNotNull(now.error, WHY).joinToString("\n\n")
      LoginState.In -> "Connected"
    },
  ) {
    ConnectButtons(now, chatGpt)
    if (now is LoginState.Out) SecondaryButton(onNext, Modifier.fillMaxWidth()) { Text("Not now") }
  }
}

/** Its part of the settings. */
@Composable
fun ChatGptSection(chatGpt: ChatGpt) {
  val state by chatGpt.state.collectAsStateWithLifecycle()
  SettingsSection("ChatGPT") {
    when (val now = state) {
      LoginState.In -> {
        SettingsNote("Connected. $WHY")
        SecondaryButton(chatGpt::signOut) { Text("Disconnect") }
      }
      is LoginState.Out -> {
        if (now.error != null) SettingsNote(now.error, error = true)
        SettingsNote(WHY)
        ConnectButtons(now, chatGpt)
      }
      is LoginState.Waiting -> {
        if (now.code != null) SelectionContainer { Text(now.code, style = MaterialTheme.typography.displaySmall) }
        SettingsNote(if (now.code == null) "Asking ChatGPT for a code…" else HOW)
        ConnectButtons(now, chatGpt)
      }
    }
  }
}

private const val HOW = "Enter this code at ChatGPT, then come back here. If ChatGPT says that codes are turned off, turn them on in its settings under Security, for Codex."

@Composable
private fun ConnectButtons(state: LoginState, chatGpt: ChatGpt) {
  val context = LocalContext.current
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  when (state) {
    is LoginState.Out -> PrimaryButton(chatGpt::signIn, Modifier.fillMaxWidth()) { Text("Connect ChatGPT") }
    is LoginState.Waiting -> {
      state.code?.let { code ->
        PrimaryButton(
          {
            scope.launch {
              clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Code", code)))
              context.startActivity(Intent(Intent.ACTION_VIEW, ChatGpt.PAGE.toUri()))
            }
          },
          Modifier.fillMaxWidth(),
        ) { Text("Copy it and open ChatGPT") }
      }
      SecondaryButton(chatGpt::signOut, Modifier.fillMaxWidth()) { Text("Cancel") }
    }
    LoginState.In -> Unit
  }
}

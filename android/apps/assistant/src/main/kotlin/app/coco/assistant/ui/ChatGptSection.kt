package app.coco.assistant.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.core.net.toUri
import app.coco.assistant.AssistantApp
import app.coco.assistant.data.LoginCode
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private val LoginSaver = Saver<LoginCode?, String>(
  save = { login -> login?.let { CocoJson.encodeToString(LoginCode.serializer(), it) } },
  restore = { CocoJson.decodeFromString(LoginCode.serializer(), it) },
)

/** The ChatGPT plan the assistant runs on: connected once with a code, then the server keeps the login fresh. */
@Composable
fun ChatGptSection() {
  val context = LocalContext.current
  val api = (context.applicationContext as AssistantApp).api
  val scope = rememberCoroutineScope()
  // Kept while the account's page is open: the screen stays where it was scrolled to, and a code goes on being waited for.
  var connected by rememberSaveable { mutableStateOf<Boolean?>(null) }
  var login by rememberSaveable(stateSaver = LoginSaver) { mutableStateOf<LoginCode?>(null) }
  var error by remember { mutableStateOf<String?>(null) }

  fun attempt(action: suspend () -> Unit) = scope.launch {
    error = null
    try {
      action()
    } catch (e: IOException) {
      error = "Couldn't reach the server."
    } catch (e: ApiException) {
      error = e.message
    }
  }

  LaunchedEffect(Unit) { attempt { connected = api.chatGpt().connected } }
  LaunchedEffect(login) {
    val code = login ?: return@LaunchedEffect
    while (login != null) {
      delay(code.intervalSec.seconds)
      try {
        if (api.pollChatGpt().connected) {
          connected = true
          login = null
        }
      } catch (_: IOException) {
        // Offline for a moment (the browser is in front): ask again.
      } catch (e: ApiException) {
        error = e.message
        login = null
      }
    }
  }

  SettingsSection("ChatGPT") {
    val code = login
    when {
      code != null -> {
        Text("Enter this code on ChatGPT's page:")
        SelectionContainer { Text(code.userCode, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace) }
        SecondaryButton({ copyAndOpen(context, code) }) { Text("Copy the code and open the page") }
        SettingsNote("Waiting for ChatGPT… The code works for 15 minutes.")
      }
      connected == true -> {
        Text("Connected.")
        SettingsNote("Talking and writing with Coco uses your ChatGPT plan.")
        SecondaryButton({ attempt { connected = api.disconnectChatGpt().connected } }) { Text("Disconnect") }
      }
      connected == false -> {
        Text("Coco talks and thinks with your ChatGPT plan. Connect it once.")
        SecondaryButton({ attempt { login = api.connectChatGpt() } }) { Text("Connect ChatGPT") }
      }
      error == null -> SettingsNote("Loading…")
      else -> SecondaryButton({ attempt { connected = api.chatGpt().connected } }) { Text("Try again") }
    }
    error?.let { SettingsNote(it, error = true) }
  }
}

private fun copyAndOpen(context: Context, code: LoginCode) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Code", code.userCode))
  try {
    context.startActivity(Intent(Intent.ACTION_VIEW, code.url.toUri()))
  } catch (_: ActivityNotFoundException) {
    // No browser: the code can be entered on another device.
  }
}

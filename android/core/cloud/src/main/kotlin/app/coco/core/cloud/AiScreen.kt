package app.coco.core.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsNote

private const val CLOUDFLARE = "cloudflare"
private const val OWN = "own"
private const val OFF = "off"

/**
 * What answers the AI features. [what] is what they do in this app: "translates messages and searches by meaning". The choice
 * holds for every app on the same server. [onDone] once it is set; at the first start "No AI" sets nothing up.
 */
@Composable
fun AiScreen(sync: CloudSync, what: String, onBack: (() -> Unit)?, onDone: () -> Unit) {
  val state by sync.state.collectAsStateWithLifecycle()
  val now = state.ai
  var picked by rememberSaveable { mutableStateOf(when (now) { null, AiChoice.Cloudflare -> CLOUDFLARE; AiChoice.Off -> OFF; is AiChoice.Own -> OWN }) }
  var url by rememberSaveable { mutableStateOf((now as? AiChoice.Own)?.url.orEmpty()) }
  var model by rememberSaveable { mutableStateOf((now as? AiChoice.Own)?.model.orEmpty()) }
  var key by remember { mutableStateOf("") } // a secret: never saved into instance state
  var sent by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(state.busy, sent) {
    if (sent && !state.busy) {
      sent = false
      if (state.error == null) onDone()
    }
  }

  FormScaffold("AI", onBack) {
    if (state.busy) {
      PaddedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
          Text(state.step!!, style = MaterialTheme.typography.bodyLarge)
        }
      }
      return@FormScaffold
    }
    Text("AI $what. Everything else works without it.", style = MaterialTheme.typography.bodyLarge)
    ChoiceCard("Cloudflare's AI", "Runs on your own Cloudflare account. The free plan includes some use every day.", selected = picked == CLOUDFLARE, onClick = { picked = CLOUDFLARE })
    ChoiceCard("Another AI service", "With your own key, from OpenRouter, OpenAI or any service with an API like OpenAI's.", selected = picked == OWN, onClick = { picked = OWN })
    ChoiceCard("No AI", "You can turn it on later in Settings.", selected = picked == OFF, onClick = { picked = OFF })
    if (picked == OWN) {
      val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
      CocoTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text("https://openrouter.ai/api/v1") }, singleLine = true, keyboardOptions = plain)
      CocoTextField(model, { model = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true, keyboardOptions = plain)
      CocoTextField(
        key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Key") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
      )
      SettingsNote("The key is kept on your own server. What you use AI for is sent to this service.")
    }
    state.error?.let { SettingsNote(it, error = true) }
    PrimaryButton(
      {
        if (picked == OFF && now == null) onDone()
        else {
          sent = true
          sync.setAi(when (picked) { CLOUDFLARE -> AiChoice.Cloudflare; OFF -> AiChoice.Off; else -> AiChoice.Own(url, model) }, key)
        }
      },
      Modifier.fillMaxWidth(),
      enabled = picked != OWN || (url.isNotEmpty() && model.isNotEmpty() && key.isNotEmpty()),
    ) { Text(if (onBack == null) "Continue" else "Save") }
  }
}

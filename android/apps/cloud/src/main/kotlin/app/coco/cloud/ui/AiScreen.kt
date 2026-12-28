package app.coco.cloud.ui

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.CloudApp
import app.coco.cloud.cloudflare.ChatGptSignIn
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.Working
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.launch

private const val CLOUDFLARE = "cloudflare"
private const val CHATGPT = "chatgpt"
private const val LLM = "llm"
private const val OWN = "own"
private const val OFF = "off"
private const val BY_HAND = "by hand"
private const val EXA = "exa"
private const val TINYFISH = "tinyfish"
private const val OPENROUTER = "openrouter"

/** The decision model that is suggested, as OpenRouter calls it. Others there: openrouter.ai/models. */
private const val JEV = "typesafe/jev-1.16"

/** What the apps on the person's server use AI for, and who does it. One choice for all of them. */
@Composable
fun AiScreen(sync: CloudSync, onBack: () -> Unit) {
  val state by sync.state.collectAsStateWithLifecycle()
  var open by rememberSaveable { mutableStateOf<AiPart?>(null) }
  val chatGpt = CloudApp.of(LocalContext.current).chatGpt
  open?.let { part ->
    val close: () -> Unit = { sync.dismiss(); chatGpt.stop(); open = null }
    BackHandler(onBack = close)
    return AiChoicePage(sync, part, onBack = close, onDone = close)
  }
  FormScaffold("AI", onBack) {
    Text("What you choose here is for all your Coco apps. Everything else in them works without AI.", style = MaterialTheme.typography.bodyLarge)
    AiPart.entries.forEach { part ->
      SettingsLink(part.title, onOpen = { open = part }) {
        state.ai?.let { Text((it[part] ?: AiChoice.Off).title, style = MaterialTheme.typography.bodyLarge) }
        (state.ai?.get(part) as? AiChoice.Own)?.let { SettingsNote(it.model) }
        SettingsNote(part.does)
      }
    }
  }
}

/** Once, after signing in to Cloudflare. Voice goes with what is chosen for text; only a service of one's own is asked about apart. */
@Composable
fun FirstAi(sync: CloudSync, onDone: () -> Unit) {
  var voice by rememberSaveable { mutableStateOf(false) }
  if (voice) AiChoicePage(sync, AiPart.Voice, onBack = null, onDone = onDone)
  else AiChoicePage(sync, AiPart.Text, onBack = null, onDone = { if (sync.state.value.ai?.text is AiChoice.Own) voice = true else onDone() })
}

private val AiPart.title
  get() = when (this) {
    AiPart.Text -> "Reading and writing"
    AiPart.Voice -> "Voice to text"
    AiPart.Search -> "Web search"
    AiPart.Decide -> "Decision model"
  }
private val AiPart.does
  get() = when (this) {
    AiPart.Text -> "Translates messages and mail, finds messages by what you mean, and works for you in Coco Jobs."
    AiPart.Voice -> "Writes down what you say into a message, a note or a search. Without internet Coco Dictation does it on the phone."
    AiPart.Search -> "Looks things up for the AI, such as what a company does, and opens pages that are hard to read."
    AiPart.Decide -> "Keeps spam out of Coco Messenger. A decision model only says yes or no: fast, and for next to nothing."
  }
private val AiPart.none
  get() = when (this) {
    AiPart.Text -> "No AI"
    AiPart.Voice -> "No voice to text"
    AiPart.Search -> "No web search"
    AiPart.Decide -> "No decision model"
  }

/** Who does [part]. [onDone] once it is set; without a way back, at the first time, "No AI" sets nothing up. */
@Composable
private fun AiChoicePage(sync: CloudSync, part: AiPart, onBack: (() -> Unit)?, onDone: () -> Unit) {
  val state by sync.state.collectAsStateWithLifecycle()
  val chatGpt = CloudApp.of(LocalContext.current).chatGpt
  val signIn by chatGpt.state.collectAsStateWithLifecycle()
  val now = state.ai?.get(part)
  val own = now as? AiChoice.Own
  // Where a name of its own stands for the address.
  fun isRouter(choice: AiChoice.Own) = part == AiPart.Decide && choice.isOpenRouter
  var picked by rememberSaveable(part) {
    mutableStateOf(when (now) { null -> if (part == AiPart.Search) CHATGPT else CLOUDFLARE; AiChoice.Cloudflare -> CLOUDFLARE; AiChoice.ChatGpt -> CHATGPT; AiChoice.Llm -> LLM; AiChoice.Off -> OFF; is AiChoice.Own -> if (isRouter(now)) OPENROUTER else OWN; AiChoice.ByHand -> BY_HAND; AiChoice.Exa -> EXA; AiChoice.TinyFish -> TINYFISH })
  }
  var url by rememberSaveable(part) { mutableStateOf(own?.takeUnless(::isRouter)?.url.orEmpty()) }
  var model by rememberSaveable(part) { mutableStateOf(own?.takeUnless(::isRouter)?.model.orEmpty()) }
  var routed by rememberSaveable(part) { mutableStateOf(own?.takeIf(::isRouter)?.model ?: JEV) }
  var key by remember(part) { mutableStateOf("") } // a secret: never saved into instance state
  var sent by rememberSaveable(part) { mutableStateOf(false) }
  LaunchedEffect(state.busy, signIn.waiting, sent) {
    if (sent && !state.busy && !signIn.waiting) {
      sent = false
      if (state.error == null && signIn.error == null) onDone()
    }
  }
  val signInAndSet: () -> Unit = {
    sync.dismiss()
    sent = true
    chatGpt.signIn { login -> sync.setAi(part, AiChoice.ChatGpt, login) }
  }

  val signInAgain: @Composable ColumnScope.() -> Unit = { TextButton(signInAndSet) { Text("Sign in again") } }

  if (signIn.waiting) {
    val stop: () -> Unit = { sent = false; chatGpt.stop() }
    BackHandler(onBack = stop)
    return FormScaffold("ChatGPT", stop) { EnterCode(signIn.code, stop) }
  }
  FormScaffold(if (onBack == null) "AI" else part.title, onBack) {
    if (state.busy) return@FormScaffold Working(state.step!!)
    Text(if (part == AiPart.Text && onBack == null) "AI ${part.does.replaceFirstChar(Char::lowercase)} Choose once for all your Coco apps; everything else works without it." else part.does, style = MaterialTheme.typography.bodyLarge)
    if (part == AiPart.Text && state.ai?.byHand == true) ChoiceCard("The key on your server", "The AI service whose key you put on your server yourself.", selected = picked == BY_HAND, onClick = { picked = BY_HAND })
    if (part != AiPart.Search) ChoiceCard("Cloudflare's AI", "Runs on your own Cloudflare account. The free plan includes some use every day.", selected = picked == CLOUDFLARE, onClick = { picked = CLOUDFLARE })
    if (part == AiPart.Decide) ChoiceCard("OpenRouter", "Jev and other decision models. You need an account there, with a little credit.", selected = picked == OPENROUTER, onClick = { if (picked != OPENROUTER) key = ""; picked = OPENROUTER })
    else ChoiceCard("ChatGPT", "Uses your ChatGPT plan, the way Codex does. You sign in with a code.", selected = picked == CHATGPT, onClick = { picked = CHATGPT }, content = if (state.ai?.chatGpt == true) signInAgain else null)
    if (part == AiPart.Search) {
      ChoiceCard("Exa", "A search engine made for AI. You need an account there; a new one starts with free credit.", selected = picked == EXA, onClick = { if (picked != EXA) key = ""; picked = EXA })
      ChoiceCard("TinyFish", "Searches, and opens pages in a real browser. You need an account there; some use every day is free.", selected = picked == TINYFISH, onClick = { if (picked != TINYFISH) key = ""; picked = TINYFISH })
    } else ChoiceCard(
      "Your own service",
      when (part) {
        AiPart.Text -> "OpenRouter, OpenAI, a server of your own: any with an API like OpenAI's. For voice to text you choose another."
        AiPart.Decide -> "OpenAI, TypeSafe, a server of your own: any with OpenAI's API for decisions, or an address that ends in /systemone."
        else -> "OpenAI, Groq, a Whisper server of your own: any with OpenAI's API for transcriptions."
      },
      selected = picked == OWN, onClick = { if (picked == OPENROUTER) key = ""; picked = OWN },
    )
    val writer = state.ai?.text
    if (part == AiPart.Decide && writer != AiChoice.Off) ChoiceCard(
      "Your AI for reading and writing", (if (writer != null) "${writer.title} answers here too. " else "It answers here too. ") + "Slower than a decision model, and it uses more of your plan.",
      selected = picked == LLM, onClick = { picked = LLM },
    )
    ChoiceCard(part.none, "You can turn it on later, here in Coco Cloud.", selected = picked == OFF, onClick = { picked = OFF })
    val engine = when (picked) { EXA -> AiChoice.Exa; TINYFISH -> AiChoice.TinyFish; else -> null }
    // The key that is there is for that address, or that search engine, only.
    val keeps = key.isEmpty() && if (engine != null) now == engine else own != null && (if (picked == OPENROUTER) isRouter(own) else url == own.url)
    if (engine != null) {
      val browser = cloudBrowser()
      KeyField(key, { key = it }, if (keeps) "Key (empty: it stays as it is)" else "Key")
      TextButton({ browser.open(if (engine == AiChoice.Exa) "https://dashboard.exa.ai/api-keys" else "https://agent.tinyfish.ai/api-keys") }) { Text("Get a key from ${engine.title}") }
      SettingsNote("The key is kept on your own server. What is searched for is sent to ${engine.title}.")
    }
    val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
    if (picked == OPENROUTER) {
      val browser = cloudBrowser()
      CocoTextField(routed, { routed = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true, keyboardOptions = plain)
      KeyField(key, { key = it }, if (keeps) "Key (empty: it stays as it is)" else "Key")
      TextButton({ browser.open("https://openrouter.ai/settings/keys") }) { Text("Get a key from OpenRouter") }
      TextButton({ browser.open("https://openrouter.ai/models?output_modalities=decisions") }) { Text("See the decision models there") }
      SettingsNote("The key is kept on your own server. Texts from numbers you don't know are sent to OpenRouter.")
    }
    if (picked == OWN) {
      CocoTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text(if (part == AiPart.Text) "https://openrouter.ai/api/v1" else "https://api.openai.com/v1") }, singleLine = true, keyboardOptions = plain)
      CocoTextField(model, { model = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true, keyboardOptions = plain)
      KeyField(key, { key = it }, if (keeps) "Key (empty: it stays as it is)" else "Key, if it wants one")
      SettingsNote("The key is kept on your own server. What you use this for is sent to that service.")
    }
    (state.error ?: signIn.error)?.let { SettingsNote(it, error = true) }
    PrimaryButton(
      {
        when {
          picked == OFF && now == null -> onDone()
          picked == CHATGPT && state.ai?.chatGpt != true -> signInAndSet()
          else -> {
            sent = true
            chatGpt.stop() // its last error, too
            sync.setAi(part, when (picked) { CLOUDFLARE -> AiChoice.Cloudflare; CHATGPT -> AiChoice.ChatGpt; LLM -> AiChoice.Llm; OFF -> AiChoice.Off; OPENROUTER -> AiChoice.Own(AiChoice.OPENROUTER, routed); BY_HAND -> AiChoice.ByHand; else -> engine ?: AiChoice.Own(url, model) }, if ((picked == OWN || picked == OPENROUTER || engine != null) && !keeps) key else null)
          }
        }
      },
      Modifier.fillMaxWidth(),
      enabled = if (engine != null) keeps || key.isNotEmpty() else if (picked == OPENROUTER) (keeps || key.isNotEmpty()) && routed.isNotEmpty() else picked != OWN || (url.isNotEmpty() && model.isNotEmpty()),
    ) { Text(if (picked == CHATGPT && state.ai?.chatGpt != true) "Sign in with ChatGPT" else if (onBack == null) "Continue" else "Save") }
  }
}

@Composable
private fun KeyField(key: String, onChange: (String) -> Unit, label: String) = CocoTextField(
  key, { onChange(it.trim()) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
  visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
)

@Composable
private fun EnterCode(code: String?, onStop: () -> Unit) {
  if (code == null) return Working("Asking ChatGPT for a code", onStop)
  val browser = cloudBrowser()
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  Text("Enter this code at ChatGPT", style = MaterialTheme.typography.titleMedium)
  Text(code, style = MaterialTheme.typography.displaySmall)
  PrimaryButton(
    { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Code", code))); browser.open(ChatGptSignIn.PAGE) } },
    Modifier.fillMaxWidth(),
  ) { Text("Copy it and open ChatGPT") }
  SettingsNote("Then come back here. If ChatGPT says that codes are turned off, turn them on in its settings under Security, for Codex.")
  Working("Waiting for you at ChatGPT", onStop)
}

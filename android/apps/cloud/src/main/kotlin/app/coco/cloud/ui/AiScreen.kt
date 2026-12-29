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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.cloud.CloudApp
import app.coco.cloud.cloudflare.ChatGptSignIn
import app.coco.cloud.server.AiAsked
import app.coco.cloud.server.AiChoice
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.Working
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.launch

/** Only here: where a name of its own stands for the address. */
private const val OPENROUTER = "openrouter"
private const val OPENROUTER_AT = "https://openrouter.ai/api/v1"

/** The decision model that is suggested, as OpenRouter calls it. Others there: openrouter.ai/models. */
private const val JEV = "typesafe/jev-1.16"

/** What the apps on the person's server use AI for, and who does it. One choice for all of them. [only]: the part another app sent the person to. */
@Composable
fun AiScreen(app: CloudApp, only: AiPart? = null, onBack: () -> Unit) {
  val state by app.server.state.collectAsStateWithLifecycle()
  var open by rememberSaveable { mutableStateOf(only) }
  open?.let { part ->
    val close: () -> Unit = { app.server.dismiss(); app.chatGpt.stop(); if (only == null) open = null else onBack() }
    BackHandler(onBack = close)
    return AiChoicePage(app, part, onBack = close, onDone = close)
  }
  FormScaffold("AI", onBack) {
    Text("Choose once for all your Coco apps. Everything else in them works without AI.", style = MaterialTheme.typography.bodyLarge)
    val ai = state.ai ?: return@FormScaffold SettingsNote("Your server doesn't answer right now.")
    AiPart.entries.forEach { part ->
      SettingsLink(part.title, onOpen = { open = part }) {
        Text(nameOf(ai[part], state.info?.ai?.get(part)), style = MaterialTheme.typography.bodyLarge)
        SettingsNote(part.does)
      }
    }
  }
}

/** Once, after the server was set up. Voice goes with what is chosen for text; only a service of one's own is asked about apart. */
@Composable
fun FirstAi(app: CloudApp, onDone: () -> Unit) {
  var voice by rememberSaveable { mutableStateOf(false) }
  if (voice) AiChoicePage(app, AiPart.Voice, onBack = null, onDone = onDone)
  else AiChoicePage(app, AiPart.Text, onBack = null, onDone = { if (app.server.state.value.ai?.text?.who == AiChoice.OWN) voice = true else onDone() })
}

/** Who does it, in words. [works]: whether it does, when nobody chose. */
fun nameOf(choice: AiChoice, works: Boolean?): String = when (choice.who) {
  "" -> if (works == true) "On" else "Off"
  AiChoice.CLOUDFLARE -> "Cloudflare's AI"
  AiChoice.CHATGPT -> "ChatGPT"
  AiChoice.EXA -> "Exa"
  AiChoice.TINYFISH -> "TinyFish"
  AiChoice.LLM -> "The AI for reading and writing"
  AiChoice.OWN -> "${choice.model}, ${choice.url.toUri().host}"
  else -> "Off"
}

// The same words as on the server's own pages (workers/coco, web/ai.tsx).
private val AiPart.title
  get() = when (this) {
    AiPart.Text -> "Reading and writing"
    AiPart.Voice -> "Voice to text"
    AiPart.Search -> "Web search"
    AiPart.Decide -> "Small decisions"
    AiPart.Live -> "Live conversation"
  }
private val AiPart.does
  get() = when (this) {
    AiPart.Text -> "Translates, searches in plain words and answers."
    AiPart.Voice -> "Writes down what you say. Without internet Coco Dictation does it on the phone."
    AiPart.Search -> "Lets the AI look things up on the web."
    AiPart.Decide -> "Answers yes or no, like whether a mail is spam."
    AiPart.Live -> "Talks with you in real time, as Coco Assistant does."
  }
private val AiPart.none
  get() = when (this) {
    AiPart.Text -> "No AI"
    AiPart.Voice -> "No voice to text"
    AiPart.Search -> "No web search"
    AiPart.Decide -> "No decisions by AI"
    AiPart.Live -> "No live conversation"
  }

/** Who does [part]. [onDone] once it is set. */
@Composable
private fun AiChoicePage(app: CloudApp, part: AiPart, onBack: (() -> Unit)?, onDone: () -> Unit) {
  val server = app.server
  val chatGpt = app.chatGpt
  val state by server.state.collectAsStateWithLifecycle()
  val signIn by chatGpt.state.collectAsStateWithLifecycle()
  val now = state.ai?.get(part) ?: AiChoice()
  val isRouter = part == AiPart.Decide && now.url == OPENROUTER_AT
  // Unless it was turned off, live conversation works as soon as there is a login.
  val hasChatGpt = state.info?.ai?.live == true || AiPart.entries.any { state.ai?.get(it)?.who == AiChoice.CHATGPT }
  var picked by rememberSaveable(part) { mutableStateOf(if (isRouter) OPENROUTER else now.who.ifEmpty { if (part == AiPart.Search || part == AiPart.Live) AiChoice.CHATGPT else AiChoice.CLOUDFLARE }) }
  var url by rememberSaveable(part) { mutableStateOf(if (isRouter) "" else now.url) }
  var model by rememberSaveable(part) { mutableStateOf(if (isRouter) "" else now.model) }
  var routed by rememberSaveable(part) { mutableStateOf(if (isRouter) now.model else JEV) }
  var key by remember(part) { mutableStateOf("") } // a secret: never saved into instance state
  var sent by rememberSaveable(part) { mutableStateOf(false) }
  LaunchedEffect(state.busy, signIn.waiting, sent) {
    if (sent && !state.busy && !signIn.waiting) {
      sent = false
      if (state.error == null && signIn.error == null) onDone()
    }
  }
  val signInAndSet: () -> Unit = {
    server.dismiss()
    sent = true
    chatGpt.signIn { login -> server.useChatGpt(part, login) }
  }
  val signInAgain: @Composable ColumnScope.() -> Unit = { TextButton(signInAndSet) { Text("Sign in again") } }
  fun pick(who: String): () -> Unit = {
    if (picked != who) key = "" // it is for one service only
    picked = who
  }

  if (signIn.waiting) {
    val stop: () -> Unit = { sent = false; chatGpt.stop() }
    BackHandler(onBack = stop)
    return FormScaffold("ChatGPT", stop) { EnterCode(signIn.code, stop) }
  }
  FormScaffold(if (onBack == null) "AI" else part.title, onBack) {
    if (state.busy) return@FormScaffold Working(state.step ?: "Setting up AI")
    Text(if (part == AiPart.Text && onBack == null) "AI ${part.does.replaceFirstChar(Char::lowercase)} Choose once for all your Coco apps; everything else works without it." else part.does, style = MaterialTheme.typography.bodyLarge)
    if (part != AiPart.Search && part != AiPart.Live) ChoiceCard("Cloudflare's AI", "Runs on your own Cloudflare account. The free plan includes some use every day.", selected = picked == AiChoice.CLOUDFLARE, onClick = pick(AiChoice.CLOUDFLARE))
    if (part == AiPart.Decide) ChoiceCard("OpenRouter", "Jev and other decision models. You need an account there, with a little credit.", selected = picked == OPENROUTER, onClick = pick(OPENROUTER))
    else ChoiceCard("ChatGPT", "${if (part == AiPart.Live) "You talk with GPT Live. " else ""}Uses your ChatGPT plan, the way Codex does. You sign in with a code.", selected = picked == AiChoice.CHATGPT, onClick = pick(AiChoice.CHATGPT), content = if (hasChatGpt) signInAgain else null)
    if (part == AiPart.Search) {
      ChoiceCard("Exa", "A search engine made for AI. You need an account there; a new one starts with free credit.", selected = picked == AiChoice.EXA, onClick = pick(AiChoice.EXA))
      ChoiceCard("TinyFish", "Searches, and opens pages in a real browser. You need an account there; some use every day is free.", selected = picked == AiChoice.TINYFISH, onClick = pick(AiChoice.TINYFISH))
    } else if (part != AiPart.Live) ChoiceCard(
      "Another service",
      when (part) {
        AiPart.Text -> "OpenRouter, OpenAI, or any other that speaks OpenAI's protocol. For voice to text you choose another."
        AiPart.Decide -> "OpenAI, TypeSafe, or any other with OpenAI's protocol for decisions, or an address that ends in /systemone."
        else -> "OpenAI, Groq, a Whisper server of your own: any with OpenAI's protocol for transcriptions."
      },
      selected = picked == AiChoice.OWN, onClick = pick(AiChoice.OWN),
    )
    if (part == AiPart.Decide) ChoiceCard("The AI for reading and writing", "It answers here too. Slower than a decision model, and it uses more of your plan.", selected = picked == AiChoice.LLM, onClick = pick(AiChoice.LLM))
    ChoiceCard(part.none, "You can turn it on later, here in Coco Cloud.", selected = picked == AiChoice.OFF, onClick = pick(AiChoice.OFF))

    val engine = picked == AiChoice.EXA || picked == AiChoice.TINYFISH
    // The key that is there is for that address, or that search engine, only.
    val hasKey = now.hasKey && when (picked) { OPENROUTER -> isRouter; AiChoice.OWN -> url == now.url; else -> picked == now.who }
    val keyLabel = if (hasKey) "Key (empty: it stays as it is)" else "Key"
    val browser = cloudBrowser()
    if (engine) {
      val name = nameOf(AiChoice(picked), null)
      KeyField(key, { key = it }, keyLabel)
      TextButton({ browser.open(if (picked == AiChoice.EXA) "https://dashboard.exa.ai/api-keys" else "https://agent.tinyfish.ai/api-keys") }) { Text("Get a key from $name") }
      SettingsNote("The key is kept encrypted on your own server. What is searched for is sent to $name.")
    }
    val plain = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
    if (picked == OPENROUTER) {
      CocoTextField(routed, { routed = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true, keyboardOptions = plain)
      KeyField(key, { key = it }, keyLabel)
      TextButton({ browser.open("https://openrouter.ai/settings/keys") }) { Text("Get a key from OpenRouter") }
      TextButton({ browser.open("https://openrouter.ai/models?output_modalities=decisions") }) { Text("See the decision models there") }
      SettingsNote("The key is kept encrypted on your own server. Texts from numbers you don't know are sent to OpenRouter.")
    }
    if (picked == AiChoice.OWN) {
      CocoTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text(if (part == AiPart.Text) OPENROUTER_AT else "https://api.openai.com/v1") }, singleLine = true, keyboardOptions = plain)
      CocoTextField(model, { model = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true, keyboardOptions = plain)
      KeyField(key, { key = it }, if (hasKey) keyLabel else "Key, if it wants one")
      SettingsNote("The key is kept encrypted on your own server. What you use this for is sent to that service.")
    }
    (state.error ?: signIn.error)?.let { SettingsNote(it, error = true) }
    val signsIn = picked == AiChoice.CHATGPT && !hasChatGpt
    PrimaryButton(
      {
        if (signsIn) signInAndSet()
        else {
          sent = true
          chatGpt.stop() // its last error, too
          server.chooseAi(
            part,
            when (picked) {
              OPENROUTER -> AiAsked(AiChoice.OWN, OPENROUTER_AT, routed, key)
              AiChoice.OWN -> AiAsked(AiChoice.OWN, url, model, key)
              else -> AiAsked(picked, key = key.takeIf { engine })
            },
          )
        }
      },
      Modifier.fillMaxWidth(),
      enabled = when {
        engine -> hasKey || key.isNotEmpty()
        picked == OPENROUTER -> (hasKey || key.isNotEmpty()) && routed.isNotEmpty()
        picked == AiChoice.OWN -> url.isNotEmpty() && model.isNotEmpty()
        else -> true
      },
    ) { Text(if (signsIn) "Sign in with ChatGPT" else if (onBack == null) "Continue" else "Save") }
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

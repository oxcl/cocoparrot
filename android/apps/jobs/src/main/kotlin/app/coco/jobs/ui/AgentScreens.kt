package app.coco.jobs.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.CheckRow
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.FormDialog
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.Inset
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.MenuField
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.Tones
import app.coco.jobs.EditAgent
import app.coco.jobs.OpenConnect
import app.coco.jobs.OpenGuide
import app.coco.jobs.data.Agent
import app.coco.jobs.data.AgentChange
import app.coco.jobs.data.Connecting
import app.coco.jobs.data.CreatedAgent
import app.coco.jobs.data.failure
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

/** Every agent, what it may do and when it was last seen; the revoked ones below, because history names them. */
@Composable
fun AgentsScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val known by control.agents.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) { control.refreshAgents() }
  val time = use24Hour()
  val (revoked, live) = known?.agents.orEmpty().partition { it.revokedAt != null }
  val none = known != null && live.isEmpty()
  ListScreen(if (none) "Assistants" else "Agents", onBack, error) {
    if (none) {
      item { WhatAssistantsDo() }
      item { PrimaryButton(onClick = { go(OpenConnect) }, modifier = Modifier.fillMaxWidth()) { Text("Connect an assistant") } }
      item { SecondaryButton(onClick = { go(EditAgent()) }, modifier = Modifier.fillMaxWidth()) { Text("Use a key instead") } }
    } else {
    item { SectionHeading("At work", addLabel = "Add") { go(EditAgent()) } }
    if (live.isEmpty()) item { Hint(if (error == null) "Loading…" else "Not loaded yet.", Modifier.padding(horizontal = 4.dp)) }
    items(live, key = { it.id }) { a -> AgentCard(a, time) { go(EditAgent(a.id)) } }
    item { ItemCard("Connect through MCP", { go(OpenConnect) }, snippet = "For ChatGPT, Claude and others: they sign in here, so there is no key to copy.") }
    }
    if (revoked.isNotEmpty()) item { SectionHeading("Revoked") }
    items(revoked, key = { it.id }) { a ->
      PaddedCard {
        Text(a.name, style = MaterialTheme.typography.titleSmall)
        Hint(agentLines(a, time).joinToString("\n"))
      }
    }
  }
}

private val ABILITIES = listOf(
  "Look for new jobs that fit what you want",
  "Say which ones suit you, and why",
  "Find out about the company and the people there",
  "Prepare your CV, a letter and the answers for the form",
)

/** What an assistant is good for, while there is none. The web says the same (web/agents.tsx). */
@Composable
private fun WhatAssistantsDo() = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
  Hint("Coco Jobs works without one. If you use Claude, ChatGPT or another assistant, you can let it work on your job hunt.", Modifier.padding(horizontal = 4.dp))
  PaddedCard {
    Text("What it can do", style = MaterialTheme.typography.titleMedium)
    ABILITIES.forEach { Point { Text(it) } }
    Text("It runs in your own Claude, ChatGPT or other account, and you choose what it may do. It can't send an application: that stays with you.")
    Hint("Once one is connected, Coco Jobs also shows what it did, what it looks for and what it needs from you. When you remove the last one, all of that goes again.")
  }
}

/** The way to [WhatAssistantsDo] from the settings. */
@Composable
fun AssistantsEntry(onOpen: () -> Unit) = ItemCard("Assistants", onOpen, snippet = "Let Claude, ChatGPT or another assistant find jobs and prepare applications. Nothing here needs one.")

/** The same without a server, which is where an assistant works. */
@Composable
fun AssistantsWithoutServer(onSetUp: () -> Unit, onBack: () -> Unit) = ListScreen("Assistants", onBack) {
  item { WhatAssistantsDo() }
  item { Hint("An assistant works on a server, not on this phone. You can have one of your own at Cloudflare, and the app sets it up for you. Your jobs move there.", Modifier.padding(horizontal = 4.dp)) }
  item { PrimaryButton(onClick = onSetUp, modifier = Modifier.fillMaxWidth()) { Text("Set up a server") } }
}

/** An agent at work: when it was last seen and what it may do. */
@Composable
private fun AgentCard(a: Agent, time: Boolean, onOpen: () -> Unit) = ItemCard(
  title = a.name,
  onClick = onOpen,
  start = { CocoAvatar(a.name) },
  snippet = agentLines(a.copy(rights = emptyList()), time).joinToString("\n"),
  body = { ChipRow { RIGHTS.filter { it.id in a.rights }.forEach { LabelPill(it.label, tone = Tones.Blue) } } },
)

/** Makes an agent (then shows what to give to the assistant, once), or changes and revokes [agentId]. */
@Composable
fun AgentScreen(agentId: String?, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val created by control.newKey.collectAsStateWithLifecycle()
  val key = created.takeIf { agentId == null }
  if (key != null) {
    NewKey(key) {
      control.forgetKey()
      onBack()
    }
    return
  }
  val known by control.agents.collectAsStateWithLifecycle()
  LaunchedEffect(known == null) { if (known == null) failure { control.refreshAgents() } }
  FormScaffold(if (agentId == null) "New agent" else "Agent", onBack) {
    val existing = agentId?.let { id -> rememberOpened(known?.agents?.firstOrNull { it.id == id }) ?: return@FormScaffold Hint("Loading…") }
    AgentForm(existing, go, onBack)
  }
}

@Composable
private fun ColumnScope.AgentForm(existing: Agent?, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
  var rights by rememberDraft(SetSerializer(String.serializer())) { existing?.rights.orEmpty().toSet() }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var revoking by remember { mutableStateOf(false) }

  /** [done] null: the screen shows what came of it itself (the new key). */
  fun run(failed: String, done: String?, block: suspend () -> Unit) {
    busy = true
    error = null
    scope.launch {
      error = failure(block)?.let { "$failed: $it" }
      busy = false
      if (error == null && done != null) {
        undo.tell(done)
        onBack()
      }
    }
  }

  PaddedCard {
    Line(name, { name = it }, "Name", hint = "History says who did what by this name")
    Text("What it may do", style = MaterialTheme.typography.titleSmall)
    RIGHTS.forEach { right ->
      val included = MANAGE in rights && right.id in MANAGE_INCLUDES
      CheckRow(right.label, right.id in rights || included, { on -> rights = if (on) rights + right.id else rights - right.id }, enabled = !busy && !included, note = right.meaning)
    }
    Hint("Every agent can read your searches, the jobs and your whole profile, except your files and who can be asked about you. None can submit an application, send a message or change your own words.")
  }
  error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
  PrimaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
    val agent = AgentChange(name.trim(), RIGHTS.map { it.id }.filter { it in rights })
    when {
      agent.name.isEmpty() -> error = "Give it a name"
      agent.rights.isEmpty() -> error = "Allow it at least one thing"
      existing == null -> run("Not made. Look in the list before you try again", null) { control.addAgent(agent) }
      else -> run("Not saved", "${agent.name} saved") { control.saveAgent(existing.id, agent) }
    }
  }) { Text(if (busy) "Saving…" else if (existing == null) "Make the agent" else "Save") }

  if (existing != null) {
    Hint(agentLines(existing.copy(rights = emptyList()), use24Hour()).joinToString("\n"))
    SecondaryButton(onClick = { go(OpenGuide(existing.id)) }) { Text("The guide it reads") }
    SecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, danger = true, onClick = { revoking = true }) { Text("Revoke ${existing.name}") }
  }
  if (revoking && existing != null) FormDialog(
    title = "Revoke ${existing.name}?",
    confirm = "Revoke",
    danger = true,
    onConfirm = {
      revoking = false
      run("Not revoked", "${existing.name} revoked") { control.revokeAgent(existing.id) }
    },
    onDismiss = { revoking = false },
  ) { Text("Its key stops working at once and can't be turned on again. What it did stays.") }
}

/** The key of an agent just made. It can't be shown again, so leaving without having taken it asks first. */
@Composable
private fun NewKey(created: CreatedAgent, onDone: () -> Unit) {
  val context = LocalContext.current
  var taken by rememberSaveable { mutableStateOf(false) }
  var leaving by remember { mutableStateOf(false) }
  val leave = { if (taken) onDone() else leaving = true }
  BackHandler(onBack = leave)
  FormScaffold("Set up ${created.agent.name}", leave) {
    Text("Give this message to your assistant. It has the key, and explains Coco Jobs and what this key may do.")
    PrimaryButton(modifier = Modifier.fillMaxWidth(), onClick = { copySecret(context, created.briefing); taken = true }) { Text("Copy the message") }
    SecondaryButton(modifier = Modifier.fillMaxWidth(), onClick = {
      val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, created.briefing)
      context.startActivity(Intent.createChooser(send, null))
      taken = true
    }) { Text("Share the message") }
    Hint("This is the only time the key is shown. If it gets lost, revoke the agent and make a new one.")
    TextButton(onClick = leave) { Text("Done") }
    Inset("The key alone", tone = Tones.Blue) {
      SelectionContainer { Text(created.key, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) }
      SecondaryButton(onClick = { copySecret(context, created.key); taken = true }) { Text("Copy only the key") }
    }
    Inset("As an MCP server", tone = Tones.Blue) {
      Hint("If your assistant takes MCP servers and a header, give it this instead of the message.")
      SelectionContainer { Text(created.mcp, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
      SecondaryButton(onClick = { copySecret(context, created.mcp); taken = true }) { Text("Copy the MCP setup") }
    }
    SectionHeading("The message")
    PaddedCard { SelectionContainer { Text(created.briefing, style = MaterialTheme.typography.bodyMedium) } }
  }
  if (leaving) FormDialog("Leave without the key?", "Leave", onDone, { leaving = false }, dismiss = "Stay", danger = true) {
    Text("You haven't copied or shared it, and it can't be shown again.")
  }
}

/** Marked as a secret, so that Android doesn't show it in the clipboard preview. */
fun copySecret(context: Context, text: String) {
  val clip = ClipData.newPlainText("Coco Jobs", text)
  clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/** ClipDescription's EXTRA_IS_SENSITIVE, whose constant came with Android 13; older versions ignore it. */
private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

/** How an assistant is connected to the MCP server, in the words of the server. */
@Composable
fun ConnectScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val control = LocalServer.current.control
  var how by remember { mutableStateOf<Connecting?>(null) }
  val error = rememberLoading(Unit) { how = control.connecting() }
  FormScaffold("Connect through MCP", onBack) {
    Hint("For assistants that take an MCP server. They sign in here, so there is no key to copy, and they read the guide by themselves.")
    error?.let { Offline(it) }
    val now = how ?: return@FormScaffold run { if (error == null) Hint("Loading…") }
    ToCopy("The address", now.address) { copyText(context, it) }
    now.ways.forEach { way ->
      SectionHeading(way.title)
      PaddedCard { way.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = MaterialTheme.typography.bodyMedium) } }
      way.command?.let { command -> ToCopy("The command", command) { copyText(context, it) } }
    }
  }
}

/** A text to take somewhere else, whole. */
@Composable
fun ToCopy(title: String, text: String, copy: (String) -> Unit) = Inset(title, tone = Tones.Blue) {
  SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
  SecondaryButton(onClick = { copy(text) }) { Text("Copy ${title.replaceFirstChar(Char::lowercase)}") }
}

private fun copyText(context: Context, text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Coco Jobs", text))

/** What agents read before they start: as [agentId] reads it, or as a key with every right. */
@Composable
fun GuideScreen(agentId: String?, onBack: () -> Unit) {
  val data = LocalServer.current.control
  val known by data.agents.collectAsStateWithLifecycle()
  var shown by rememberSaveable { mutableStateOf(agentId) }
  var guide by remember { mutableStateOf<String?>(null) }
  val error = rememberLoading(shown) { guide = data.guide(shown) }
  LaunchedEffect(Unit) { failure { data.refreshAgents() } }
  val agents = known?.agents.orEmpty().filter { it.revokedAt == null }

  FormScaffold("Guide", onBack) {
    MenuField(listOf(null) + agents.map { it.id }, shown, { if (it != shown) { shown = it; guide = null } }, { id -> agents.firstOrNull { it.id == id }?.name ?: "An agent" }, label = "As it is read by", placeholder = ANYONE)
    error?.let { Offline(it) }
    guide?.let { text -> PaddedCard { SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) } } } ?: run { if (error == null) Hint("Loading…") }
  }
}

private const val ANYONE = "An agent with every right"

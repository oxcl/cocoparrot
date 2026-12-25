package app.coco.assistant.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.assistant.AssistActivity
import app.coco.assistant.call.CallState
import app.coco.assistant.call.Problem
import app.coco.assistant.chat.ChatModel
import app.coco.assistant.chat.ChatState
import app.coco.assistant.data.Conversation
import app.coco.assistant.data.Role
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.DrawerEntry
import app.coco.core.ui.DrawerHeading
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.LoadingFooter
import app.coco.core.ui.MessageComposer
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.ServerDrawer
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** The app's first screen: the open conversation, and all of them in the sidebar. */
@Composable
fun ChatScreen(model: ChatModel, onSettings: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val drawer = rememberDrawerState(DrawerValue.Closed)
  val keyboard = LocalSoftwareKeyboardController.current
  val close: () -> Unit = { scope.launch { drawer.close() } }
  LifecycleResumeEffect(model) {
    model.refresh()
    onPauseOrDispose { }
  }
  LaunchedEffect(drawer.isOpen) {
    if (!drawer.isOpen) return@LaunchedEffect
    keyboard?.hide()
    model.refresh() // a title may have been written meanwhile
  }
  BackHandler(drawer.isOpen, close)
  ModalNavigationDrawer(
    drawerState = drawer,
    drawerContent = {
      ServerDrawer(null, null, onSelect = {}, onSettings = { close(); onSettings() }) {
        History(model, onChosen = close)
      }
    },
  ) {
    OpenConversation(model, onMenu = { scope.launch { drawer.open() } }, onSettings = onSettings, onTalk = { talk(context, model.state.id) })
  }
}

/** Opens the card that listens, to go on with this conversation by voice. */
private fun talk(context: Context, conversation: String) =
  context.startActivity(Intent(context, AssistActivity::class.java).putExtra(AssistActivity.CONVERSATION, conversation))

@Composable
private fun History(model: ChatModel, onChosen: () -> Unit) {
  DrawerEntry("New chat", Icons.Outlined.Add, selected = false, onClick = { model.new(); onChosen() })
  val all = model.conversations
  model.error?.let { SettingsNote(it, error = true, modifier = Modifier.padding(12.dp)) }
  when {
    all == null -> if (model.error == null) LoadingFooter()
    all.isEmpty() -> SettingsNote("Your conversations with Coco will be here, spoken and written.", modifier = Modifier.padding(12.dp))
    else -> {
      all.groupBy { dayGroup(it.updatedAt) }.forEach { (day, some) ->
        Box(Modifier.padding(top = 10.dp)) { DrawerHeading(day) }
        some.forEach { c ->
          DrawerEntry(c.title, Icons.Outlined.ChatBubbleOutline, selected = c.id == model.state.id, onClick = { model.open(c.id); onChosen() })
        }
      }
      if (model.hasMore) DrawerEntry("Show older ones", Icons.Outlined.ExpandMore, selected = false, onClick = model::more)
    }
  }
}

/** The part of the list a conversation belongs to, by the days since something was said in it. */
internal fun dayGroup(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
  fun day(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toEpochDay()
  return when (day(now) - day(at)) {
    in Long.MIN_VALUE..0 -> "Today"
    1L -> "Yesterday"
    in 2..7 -> "Last week"
    else -> "Older"
  }
}

@Composable
private fun OpenConversation(model: ChatModel, onMenu: () -> Unit, onSettings: () -> Unit, onTalk: () -> Unit) {
  val state = model.state
  val known: Conversation? = model.conversations?.firstOrNull { it.id == state.id }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var deleting by remember { mutableStateOf<Conversation?>(null) }
  Scaffold(
    topBar = {
      CocoTopBar(
        known?.title ?: CocoTheme.brand.appName,
        navigation = { IconButton(onMenu) { Icon(Icons.Outlined.Menu, "Menu") } },
        actions = {
          if (known != null) IconButton({ scope.launch { model.report()?.let { share(context, it) } } }) { Icon(Icons.Outlined.Share, "Share all of it, with what Coco did") }
          if (known != null) IconButton({ deleting = known }) { Icon(Icons.Outlined.Delete, "Delete this conversation") }
          if (state.turns.isNotEmpty()) IconButton(model::new) { Icon(Icons.Outlined.Add, "New chat") }
        },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
      // The sidebar says it too, but it is closed while something is deleted.
      model.error?.let { ErrorBanner(it) { model.error = null } }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when {
          state.loading -> CenteredProgress()
          state.turns.isEmpty() -> Greeting(state.problem, onSettings, onTalk, onRetry = { model.open(state.id) }.takeIf { known != null })
          else -> Turns(state, onSettings, model::picture)
        }
      }
      Row(verticalAlignment = Alignment.Bottom) {
        val side = Modifier.padding(start = 12.dp, bottom = 8.dp).size(48.dp)
        if (state.answering) FilledTonalIconButton(model::stop, side) { Icon(Icons.Outlined.Stop, "Stop") }
        else FilledTonalIconButton(onTalk, side) { Icon(Icons.Outlined.Mic, "Talk to Coco") }
        MessageComposer(model.draft, { model.draft = it }, "Message Coco", onSend = model::send, modifier = Modifier.weight(1f))
      }
    }
  }
  deleting?.let { ConfirmDelete("Delete this conversation?", "\"${it.title}\" is deleted for good, and Coco forgets it.", onDismiss = { deleting = null }) { model.delete(it.id) } }
}

/** A conversation that hasn't begun. */
@Composable
private fun Greeting(problem: Problem?, onSettings: () -> Unit, onTalk: () -> Unit, onRetry: (() -> Unit)?) = Column(
  Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
  horizontalAlignment = Alignment.CenterHorizontally,
  verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
) {
  Text("How can I help?", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
  if (problem != null) ProblemNotice(problem, onSettings)
  if (onRetry != null && problem != null) SecondaryButton(onRetry) { Text("Try again") }
  else SecondaryButton(onTalk, icon = Icons.Outlined.Mic) { Text("Talk to Coco") }
}

@Composable
private fun Turns(state: ChatState, onSettings: () -> Unit, picture: suspend (String) -> ByteArray) {
  // Laid out from the bottom: the newest words stay in sight while they come, unless someone scrolled up to read.
  val list = rememberLazyListState()
  val asked = state.turns.count { it.role == Role.User }
  LaunchedEffect(state.id, asked) { list.scrollToItem(0) }
  LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(16.dp)) {
    if (state.problem != null) item(key = "problem") { ProblemNotice(state.problem, onSettings) }
    if (state.answering && state.turns.last().role == Role.User) item(key = "thinking") {
      Text("Thinking…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    for (i in state.turns.size downTo 0) {
      state.steps[i]?.let { steps -> item(key = "steps $i") { StepsView(steps, picture) } }
      if (i > 0) item(key = i) { TurnView(state.turns[i - 1]) }
    }
  }
}

@Composable
private fun TurnView(turn: CallState.Turn) = SelectionContainer {
  if (turn.role == Role.User) Column(Modifier.fillMaxWidth()) { Bubble(turn) } else MarkdownText(turn.text)
}

/** Why there is no answer. The question is back in its field. */
@Composable
private fun ProblemNotice(problem: Problem, onSettings: () -> Unit) {
  val context = LocalContext.current
  when (problem) {
    Problem.ChatGpt -> NoticeCard("Connect ChatGPT", text = "Coco thinks with your ChatGPT plan. Connect it once in the settings.", action = "Open the settings", onAction = onSettings)
    is Problem.Limit -> NoticeCard("ChatGPT limit reached", text = "You've used up your plan for now. " + (problem.until?.let { "It's back ${at(it, context)}." } ?: "Try again later."))
    Problem.Offline, Problem.Lost -> NoticeCard("Can't connect", text = "Check your internet connection and try again.")
    Problem.SignIn -> NoticeCard("Sign in again", text = "Your Coco account is signed out on this phone.", action = "Open the settings", onAction = onSettings)
    Problem.Microphone, Problem.MicrophoneBusy, Problem.Failed -> NoticeCard("That didn't work", text = "Coco can't answer right now. Try again in a moment.")
  }
}

package app.coco.assistant.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.AssistActivity
import app.coco.assistant.AssistantApp
import app.coco.assistant.AssistantBrand
import app.coco.assistant.BuildConfig
import app.coco.assistant.data.Conversation
import app.coco.core.common.CocoTime
import app.coco.core.speech.Recognizer
import app.coco.core.ui.BottomTab
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.TabAction
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.aboveBar
import app.coco.core.ui.rememberListSelection
import app.coco.core.update.AboutSection

/** What was talked about, the settings, and between them the button to talk. */
@Composable
fun HomeScreen(app: AssistantApp, onOpen: (Conversation) -> Unit, onRecordVoice: () -> Unit, onTestSpeed: () -> Unit) {
  val context = LocalContext.current
  val all by app.history.all.collectAsStateWithLifecycle()
  var tab by rememberSaveable { mutableIntStateOf(0) }
  var deleting by remember { mutableStateOf<Set<String>>(emptySet()) }
  val ids = remember(all) { all.orEmpty().map { it.id } }
  val selection = rememberListSelection(ids)
  TabbedHome(
    listOf(BottomTab("Conversations", Icons.Outlined.Forum), BottomTab("Settings", Icons.Outlined.Tune)),
    tab, { tab = it; selection.clear() },
    selectionActions = if (!selection.active) null else listOf(
      selection.allAction(ids),
      SelectionAction("Delete", Icons.Outlined.Delete, danger = true) { deleting = ids.filter { it in selection }.toSet() },
    ),
    action = TabAction("Talk", Icons.Outlined.Mic) { context.startActivity(Intent(context, AssistActivity::class.java)) },
  ) { shown ->
    if (shown == 0) CocoScaffold(topBar = { if (selection.active) SelectionTopBar(selection) else CocoTopBar("Conversations") }) { padding ->
      val list = all
      if (list == null) CenteredProgress(Modifier.padding(padding))
      else CocoPagedList(list, { it.id }, Modifier.padding(padding), emptyText = "Nothing yet. Touch the microphone and say something.") {
        CocoListRow(
          it.title, CocoTime.short(context, it.began), { if (selection.active) selection.toggle(it.id) else onOpen(it) },
          snippet = it.lines.lastOrNull { line -> !line.mine }?.said, selected = selection.tick(it.id), onLongClick = { selection.toggle(it.id) },
        )
      }
    } else SettingsTab(app, onRecordVoice, onTestSpeed)
  }
  if (deleting.isNotEmpty()) ConfirmDelete(
    if (deleting.size == 1) "Delete this conversation?" else "Delete ${deleting.size} conversations?", "This can't be undone.", { deleting = emptySet() },
  ) {
    app.history.delete(deleting)
    selection.clear()
  }
}

@Composable
private fun SettingsTab(app: AssistantApp, onRecordVoice: () -> Unit, onTestSpeed: () -> Unit) = SettingsScaffold(onBack = null) {
  val context = LocalContext.current
  LiveModelLink(app.chatGpt)
  YourVoiceSection(app.voice, onRecordVoice)
  SettingsSection("The assistant") {
    var name by rememberSaveable { mutableStateOf(app.settings.name) }
    CocoTextField(
      name, { name = it.take(40); if (it.isNotBlank()) app.settings.name = name.trim() }, Modifier.fillMaxWidth(),
      label = { Text("Its name") }, singleLine = true,
    )
    SettingsNote("Make it the phone's assistant, and holding the power button or swiping from a corner starts a conversation, also over the lock screen.")
    SecondaryButton({ openAssistantSettings(context) }) { Text("Choose the phone's assistant") }
  }
  if (Recognizer.runsHere) SettingsLink("Speed test", onTestSpeed) { SettingsNote("An experiment: how fast the phone itself writes down what you say, next to GPT Live.") }
  AboutSection(AssistantBrand.appName, BuildConfig.VERSION_NAME)
}

private fun openAssistantSettings(context: Context) = try {
  context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
} catch (_: ActivityNotFoundException) {
  context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
}

/** Everything that was said in one conversation. */
@Composable
fun ConversationScreen(conversation: Conversation, onBack: () -> Unit) = CocoScaffold(topBar = { CocoTopBar(CocoTime.full(LocalContext.current, conversation.began), onBack) }) { padding ->
  SelectionContainer {
    Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(aboveBar(padding)).padding(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { conversation.lines.forEach { LineView(it.mine, it.said, it.heard, it.stranger) } }
  }
}

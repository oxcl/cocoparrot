package app.coco.messenger.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.common.CocoTime
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.FormDialog
import app.coco.core.ui.ListSheet
import app.coco.core.ui.RowMark
import app.coco.core.ui.SendLaterSheet
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SheetRow
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.data.Attachment
import app.coco.messenger.data.ScheduledText
import app.coco.messenger.data.contactName
import app.coco.messenger.sms.Scheduled
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** When [s] goes out, always with the day. */
@Composable
private fun whenOf(s: ScheduledText) = CocoTime.full(LocalContext.current, s.at)

/** Everything that waits to be sent, the soonest first. */
@Composable
fun ScheduledScreen(onBack: () -> Unit) {
  val all by Cloud.scheduled.collectAsStateWithLifecycle()
  var opened by remember { mutableStateOf<ScheduledText?>(null) }
  opened?.let { ScheduledSheet(it) { opened = null } }
  CocoScaffold(topBar = { CocoTopBar("Scheduled", onBack) }) { padding ->
    if (all.isEmpty()) return@CocoScaffold Text(
      "Nothing is scheduled. Hold the send button in a chat to send a message later.",
      Modifier.padding(padding).padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ListSheet(Modifier.padding(padding)) {
      LazyColumn(Modifier.fillMaxSize()) {
        items(all, key = { it.id }) { s ->
          CocoListRow(
            title = contactName(s.address),
            time = "",
            onClick = { opened = s },
            subtitle = if (s.failed) "Not sent" else whenOf(s),
            snippet = summary(s),
            leading = if (s.failed) ({ RowMark(Icons.Outlined.ErrorOutline, "Not sent", MaterialTheme.colorScheme.error) }) else null,
          )
        }
      }
    }
  }
}

private fun summary(s: ScheduledText) = listOfNotNull(
  when (s.pictures.size) { 0 -> null; 1 -> "Picture"; else -> "${s.pictures.size} pictures" },
  s.body.ifBlank { null },
).joinToString("\n")

/** In its chat, under everything that was sent. */
@Composable
fun ScheduledBubble(s: ScheduledText, onOpen: (() -> Unit)?) {
  val context = LocalContext.current
  Bubble(
    s.body, s.at, fromMe = true, time = whenOf(s), state = if (s.failed) "failed" else "scheduled", note = "Not sent".takeIf { s.failed }, links = false,
    attachments = remember(s) { picturesOf(context, s) }, onClick = onOpen,
  )
}

/** What can be done with a scheduled text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledSheet(s: ScheduledText, onClose: () -> Unit) {
  val context = LocalContext.current
  val scope = (context.applicationContext as CocoApp).scope
  var page by rememberSaveable { mutableStateOf<String?>(null) }
  fun act(block: suspend () -> Unit) {
    onClose()
    scope.launch { runCatching { block() }.onFailure { Cloud.notice(it.message ?: "That didn't work") } }
  }
  when (page) {
    "time" -> return SendLater(onPick = { at -> act { Scheduled.change(context, s, at = at) } }, onDismiss = onClose, title = "Change the time")
    "text" -> {
      var body by rememberSaveable { mutableStateOf(s.body) }
      return FormDialog("Edit the message", "Save", enabled = body.isNotBlank() || s.pictures.isNotEmpty(), onConfirm = { act { Scheduled.change(context, s, body = body.trim()) } }, onDismiss = onClose) {
        CocoTextField(body, { body = it }, minLines = 3, modifier = Modifier.fillMaxWidth())
      }
    }
  }
  ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
      Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(if (s.failed) "This wasn't sent" else whenOf(s), style = MaterialTheme.typography.titleLarge)
        Text("To ${contactName(s.address)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      SheetRow(Icons.AutoMirrored.Outlined.Send, "Send now") { act { Scheduled.change(context, s, at = System.currentTimeMillis()) } }
      SheetRow(Icons.Outlined.Schedule, "Change the time") { page = "time" }
      if (!s.failed) SheetRow(Icons.Outlined.Edit, "Edit the message") { page = "text" }
      SheetRow(Icons.Outlined.Delete, "Delete", danger = true) { act { Scheduled.remove(context, s) } }
    }
  }
}

/** [SendLaterSheet], and what Android has to allow for the exact minute. */
@Composable
fun SendLater(onPick: (Long) -> Unit, onDismiss: () -> Unit, title: String = "Send later") {
  val context = LocalContext.current
  SendLaterSheet(
    onPick = { at ->
      onPick(at)
      Toast.makeText(context, "Goes out ${CocoTime.full(context, at)}", Toast.LENGTH_LONG).show()
    },
    onDismiss = onDismiss, title = title,
    note = {
      SettingsNote("This phone sends it, so it has to be on then.", modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
      ExactTimes("It may go out some minutes late, unless you allow exact alarms.")
    },
  )
}

/** A text on its way out after Send: for these few seconds it can be taken back. */
@Composable
fun SoonBubble(s: ScheduledText, onUndo: () -> Unit) {
  val left by produceState(leftOf(s), s) {
    while (value > 0) {
      delay(200)
      value = leftOf(s)
    }
  }
  val typed = Cloud.sentTranslations.typedFor(s.body)
  val context = LocalContext.current
  Bubble(
    typed ?: s.body, s.at, fromMe = true, sent = s.body.takeIf { typed != null }, state = "sending",
    attachments = remember(s) { picturesOf(context, s) }, undoIn = left.takeIf { it > 0 }, onUndo = onUndo,
  )
}

/** The seconds until [s] goes out. */
private fun leftOf(s: ScheduledText) = ((s.at - System.currentTimeMillis() + 999) / 1000).toInt()

private fun picturesOf(context: Context, s: ScheduledText) = Scheduled.pictures(context, s).map { Attachment("image/*", uri = "$it") }

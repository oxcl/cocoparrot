package app.coco.messenger.ui.screens

import android.provider.Telephony.Sms
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.Decision
import app.coco.core.ai.LanguageDetector
import app.coco.core.ai.Languages
import app.coco.core.ai.SendDialog
import app.coco.core.ai.TranslatableRow
import app.coco.core.ai.TranslateBar
import app.coco.core.ai.TranslateWhatShows
import app.coco.core.ai.TranslatingPill
import app.coco.core.ai.rememberConversationTranslation
import app.coco.core.push.CocoNotifier
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.MessageComposer
import app.coco.core.ui.NoticeCard
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.withoutResent
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.data.contactName
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.sms.SmsSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A conversation of this phone's own SMS: signed out, or on a SIM the server doesn't know yet. (Any other is a
 * [ConversationView].) Translating is the server's work, so signed out it asks to sign in.
 */
@Composable
fun ThreadScreen(threadId: Long, address: String, onBack: () -> Unit, onSettings: () -> Unit, onSignIn: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val repo = remember { SmsRepository(context) }
  val stored by remember(threadId) { repo.observeThread(threadId) }.collectAsStateWithLifecycle(initialValue = emptyList())
  var draft by rememberSaveable { mutableStateOf("") }
  val messages = remember(stored) { withoutResent(stored) }
  val number = messages.lastOrNull()?.address ?: address
  val title = contactName(number)

  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val contact = "sms:${addressKey(number)}"
  val received = remember(messages) { messages.filter { it.isIncoming }.map { it.body } }
  val translation = if (registered) rememberConversationTranslation(Cloud.api(context).translate, Cloud.translation, Cloud.sentTranslations, contact, received) else null
  val list = rememberLazyListState()
  ShowNewest(list, messages.lastOrNull()?.id, mine = messages.lastOrNull()?.isIncoming == false)
  if (translation != null) {
    TranslateWhatShows(translation, list, remember(messages) { messages.asReversed().map { m -> TranslatableRow(m.id, m.body.takeIf { m.isIncoming }) } })
  }

  // Opening the chat marks it read (locally, in the cloud, and clears its notifications).
  LaunchedEffect(messages.size) {
    val changed = withContext(Dispatchers.IO) { repo.markThreadRead(threadId) }
    if (changed.isNotEmpty()) {
      CocoNotifier.cancelThread(context, MessengerItems.localThread(threadId))
      CloudSync.action(context, CloudSync.Action.READ, changed)
    }
  }

  LifecycleResumeEffect(number) {
    MessengerItems.onScreen = addressKey(number)
    onPauseOrDispose { MessengerItems.onScreen = null }
  }
  fun send(text: String, subId: Int = -1) {
    scope.launch(Dispatchers.IO) {
      runCatching { SmsSender.send(context, number, text, subId = subId) }.onFailure {
        withContext(Dispatchers.Main) { Toast.makeText(context, "Couldn't send: ${it.message}", Toast.LENGTH_LONG).show() }
      }
    }
  }

  Scaffold(
    topBar = { CocoTopBar(title, onBack, number.takeIf { it != title }, avatar = { CocoAvatar(title, size = 38.dp) }) { CallButton(number) } },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
      if (translation != null) TranslateBar(translation, what = "conversation", contact = title, onSettings = onSettings)
      else SignInToTranslate(received, contact, onSignIn)
      Box(Modifier.weight(1f).fillMaxWidth()) {
      LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        reverseLayout = true,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        items(messages.asReversed(), key = { it.id }) { m ->
          Bubble(m, (if (m.isIncoming) translation?.translated(m.body) else translation?.typedFor(m.body)) ?: m.body,
            onResend = if (m.type == Sms.MESSAGE_TYPE_FAILED && canReceive(number)) ({ send(m.body, m.subId) }) else null)
        }
      }
      if (translation != null) TranslatingPill(translation.busy || translation.outgoing?.asks == false, Modifier.fillMaxWidth())
      }
      if (translation != null) SendDialog(translation, ::smsNote)
      fun deliver(typed: String, text: String) {
        if (draft.trim() == typed) draft = "" // not what was written while it was being translated
        send(text)
      }
      if (!canReceive(number)) NoReplies(title)
      else MessageComposer(draft, { draft = it }, "Message", onSend = {
        val typed = draft.trim()
        if (translation != null) translation.send(typed) { deliver(typed, it) } else deliver(typed, typed)
      })
    }
  }
}

/** Where the translate bar would ask, on a phone that isn't signed in: why it can't, and the way to change that. */
@Composable
private fun SignInToTranslate(received: List<String>, contact: String, onSignIn: () -> Unit) {
  val settings by Cloud.translation.settings.collectAsStateWithLifecycle()
  val language = remember(received) { LanguageDetector.dominant(received) } ?: return
  if (settings.decide(language, contact) == Decision.Hidden) return
  NoticeCard(
    "Sign in to translate from ${Languages.name(language)}",
    Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
    action = "Sign in",
    onAction = onSignIn,
  )
}

/** A message of this phone's SMS database, drawn with the same bubble as cloud conversations. */
@Composable
private fun Bubble(m: SmsMessage, body: String, onResend: (() -> Unit)?) = Bubble(
  onResend = onResend,
  body = body,
  date = m.date,
  fromMe = !m.isIncoming,
  sent = m.body.takeIf { !m.isIncoming && it != body },
  failed = m.type == Sms.MESSAGE_TYPE_FAILED,
  status = when (m.type) {
    Sms.MESSAGE_TYPE_OUTBOX, Sms.MESSAGE_TYPE_QUEUED -> "Sending…"
    Sms.MESSAGE_TYPE_FAILED -> "Failed"
    else -> null
  },
)

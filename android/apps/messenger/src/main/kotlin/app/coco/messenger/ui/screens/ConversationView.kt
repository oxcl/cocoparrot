package app.coco.messenger.ui.screens

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.telephony.SmsMessage
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.coco.core.ai.Decision
import app.coco.core.ai.LanguageDetector
import app.coco.core.ai.SendDialog
import app.coco.core.ai.TranslatableRow
import app.coco.core.ai.TranslateBar
import app.coco.core.ai.TranslateOffer
import app.coco.core.ai.TranslateWhatShows
import app.coco.core.ai.TranslatingPill
import app.coco.core.ai.rememberConversationTranslation
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.MessageComposer
import app.coco.core.ui.PinchForSize
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionBar
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.StarButton
import app.coco.core.ui.TickBox
import app.coco.core.ui.colors
import app.coco.core.ui.rememberListSelection
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudMessage
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.StateRequest
import app.coco.messenger.cloud.addressKey as keyOf
import app.coco.messenger.cloud.canAnswer
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.groupOf
import app.coco.messenger.cloud.hasLines
import app.coco.messenger.cloud.with
import app.coco.messenger.cloud.withoutResent
import app.coco.messenger.data.Attachment
import app.coco.messenger.data.ChatLook
import app.coco.messenger.data.BubbleShape
import app.coco.messenger.data.Fetch
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.Reminder
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.ScheduledText
import app.coco.messenger.data.contactName
import app.coco.messenger.mms.MmsDownload
import app.coco.messenger.mms.MmsSender
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.sms.Scheduled
import app.coco.messenger.ui.Translating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One conversation (a contact on one line): the chat screen. Without an account the line is PHONE, this phone's SMS. (Peek, from a notification, shows the
 * end of it with the shared core:ui Peek card: see PeekActivity.)
 *
 * It draws immediately from the cache / this phone's SMS, then loads the server's copy, again
 * whenever something changes, here or on another device.
 */
@Composable
fun ConversationView(
  lineId: Int,
  addressKey: String,
  address: String,
  onClose: () -> Unit,
  onSettings: () -> Unit,
  onSetUp: () -> Unit,
  trash: Boolean = false,
) {
  val looks by Cloud.looks.collectAsStateWithLifecycle()
  ChatLooks(looks[addressKey]) { Conversation(lineId, addressKey, address, looks[addressKey] ?: ChatLook(), onClose, onSettings, onSetUp, trash) }
}

@Composable
private fun Conversation(
  lineId: Int,
  addressKey: String,
  address: String,
  look: ChatLook,
  onClose: () -> Unit,
  onSettings: () -> Unit,
  onSetUp: () -> Unit,
  trash: Boolean,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val appScope = (context.applicationContext as CocoApp).scope
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // First frame comes from memory only (no disk, no database: the chat must open instantly); the disk cache and this
  // phone's own SMS are merged in right after, then the server's copy.
  var thread by remember(lineId, addressKey) { mutableStateOf(if (trash) null else Cloud.memorySnapshot(lineId, addressKey)) }
  var error by remember { mutableStateOf<String?>(null) }
  var text by rememberSaveable(lineId, addressKey) { mutableStateOf("") }
  // The draft as the server last gave it to this screen (null until the server answered). Only a draft that differs
  // from it is saved on leaving, so a stale screen never overwrites a draft written elsewhere.
  var loadedDraft by rememberSaveable(lineId, addressKey) { mutableStateOf<String?>(null) }
  val pictures = rememberPickedPictures(lineId, addressKey)
  var marking by remember(lineId, addressKey) { mutableStateOf(false) }
  // An action that closes the chat was tapped: a chat marked unread isn't read again on its way out.
  var leaving by remember(lineId, addressKey) { mutableStateOf(false) }
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val changes by Cloud.changes.collectAsStateWithLifecycle()
  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  val allReminders by Cloud.reminders.collectAsStateWithLifecycle()
  val reminders = remember(allReminders, addressKey) { allReminders.filter { it.key == addressKey }.associateBy { it.date } }

  /** Throws when it failed. */
  suspend fun load() {
    runCatching { Cloud.thread(context, lineId, addressKey, address, trash) }
      .onSuccess { fresh ->
        thread = withContext(Dispatchers.IO) { if (trash || lineId == PHONE) fresh else Cloud.mergeLocal(context, fresh, lineId, addressKey, address) }
        error = null
        if (loadedDraft == null) {
          val draft = fresh.with(Cloud.changes.value).conversation.draft.orEmpty()
          loadedDraft = draft
          if (text.isEmpty()) text = draft
        }
      }
      .onFailure {
        if (it is CancellationException) throw it // the screen closed mid-load: not an error
        error = it.message ?: "Offline"
        // The draft it had. Left as it is, it is not saved again.
        if (text.isEmpty() && loadedDraft == null) Cloud.knownDraft(lineId, addressKey)?.let { draft ->
          text = draft
          loadedDraft = draft
        }
        throw it
      }
  }

  fun act(label: String, closeAfter: Boolean, block: suspend () -> Unit) {
    if (closeAfter) leaving = true
    scope.launch {
      runCatching { block() }
        .onSuccess { if (closeAfter) onClose() }
        .onFailure {
          if (it is CancellationException) throw it
          leaving = false
          Toast.makeText(context, "$label failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }
  }

  LaunchedEffect(lineId, addressKey) {
    if (!trash && lineId != PHONE) withContext(Dispatchers.IO) { Cloud.localSnapshot(context, lineId, addressKey, address) }?.let { snap ->
      // Don't replace a server copy that raced in first.
      if (thread == null || thread?.messages.orEmpty().size < snap.messages.size) thread = snap
    }
    // Only while on screen: a chat left in the back stack doesn't keep loading (or reading new messages).
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      MessengerItems.onScreen = addressKey
      // Clear this conversation's notifications as soon as it's on screen.
      withContext(Dispatchers.IO) { Cloud.markLocalRead(context, lineId, addressKey, Long.MAX_VALUE) }
      try {
        Cloud.screens.whileShown { load() }
      } finally {
        if (MessengerItems.onScreen == addressKey) MessengerItems.onScreen = null
      }
    }
  }

  // With what was done here and the server hasn't heard yet.
  val current = remember(thread, changes) { thread?.with(changes)?.let(::withoutResent) }
  val conv = current?.conversation
  val resumed by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
  // Having the chat open reads it (for you, on all your clients), including messages that arrive while it's open.
  LaunchedEffect(conv?.unread, resumed) {
    if (!trash && conv != null && conv.unread > 0 && !marking && !leaving &&
      resumed.isAtLeast(Lifecycle.State.RESUMED)
    ) {
      marking = true
      runCatching { Cloud.setState(context, lineId, addressKey, StateRequest(read = true)) }
      marking = false
    }
  }
  // Leaving with unsent text keeps it as a draft (yours, on every client); clearing it removes the draft.
  DisposableEffect(lineId, addressKey) {
    onDispose {
      if (trash) return@onDispose
      val current = text.trim()
      val known = loadedDraft
      val changed = if (known == null) current.isNotEmpty() else current != known.trim()
      if (changed) appScope.launch { runCatching { Cloud.saveDraft(context, lineId, address, current) } }
    }
  }

  val number = conv?.address ?: address
  val title = contactName(number)
  val views by Cloud.sidebar.sidebar.collectAsStateWithLifecycle()
  // Which of the own lines it is on, for someone with more than one; that its phone is offline, for everyone.
  val ownLine = conv?.let { listOfNotNull(it.line.takeIf { views?.hasLines == true }, "phone offline".takeIf { _ -> !it.lineOnline }).joinToString(" · ") }
  val subtitle = listOfNotNull((groupOf(number)?.joinToString(", ") ?: number).takeIf { it != title }, ownLine?.ifEmpty { null }).joinToString("\n")
  val messages = current?.messages.orEmpty()
  // Chrome-style translation of what the other side wrote (core:ai): the bar asks, the bubbles show the answer.
  val received = remember(messages) { messages.filter { !it.fromMe && it.text.isNotBlank() }.map { it.text } }
  // It is the server's work: without one the bar asks all the same, and says what it takes.
  val contact = "sms:$addressKey"
  val translation = if (registered) rememberConversationTranslation(Cloud.api(context).translate, Cloud.translation, Cloud.sentTranslations, contact, received) else null
  val list = rememberLazyListState()
  if (translation != null) TranslateWhatShows(translation, list, remember(messages) { messages.asReversed().map { m -> TranslatableRow(m.id, m.text.takeIf { !m.fromMe && it.isNotBlank() }) } })
  val pending = current?.pending.orEmpty()
  val allScheduled by Cloud.scheduled.collectAsStateWithLifecycle()
  val scheduled = remember(allScheduled, lineId, addressKey) { if (trash) emptyList() else allScheduled.filter { keyOf(it.address) == addressKey && Scheduled.lineOf(context, it) == lineId } }
  var opened by remember { mutableStateOf<ScheduledText?>(null) }
  opened?.let { ScheduledSheet(it) { opened = null } }
  ShowNewest(list, scheduled.maxOfOrNull { it.id }?.let { "s$it" } ?: pending.lastOrNull()?.let { "p" + it.id } ?: messages.lastOrNull()?.id, mine = scheduled.isNotEmpty() || pending.isNotEmpty() || messages.lastOrNull()?.fromMe == true)
  // Selection mode, like the chat list: long-press selects a message, taps add or remove, the actions replace the composer.
  val selection = rememberListSelection(remember(messages) { messages.map { it.id } })
  val selecting = selection.active
  val shown: (CloudMessage) -> String = { m -> (if (m.fromMe) Cloud.sentTranslations.typedFor(m.text) else translation?.translated(m.text)) ?: m.text }

  /** Sends a text that failed again, as it was: it takes the failed one's place (see [withoutResent]). */
  fun resend(body: String) = act("Sending", false) { Cloud.send(context, lineId, number, body) }
  /** The same for an MMS, which only the phone it is on can send again. */
  fun resend(m: CloudMessage): (() -> Unit)? {
    if (!m.isMms) return { resend(m.body) }
    val id = m.localId.takeIf { Cloud.isOwn(context, lineId) } ?: return null
    return { appScope.launch(Dispatchers.IO) { MmsSender.again(context.applicationContext, id) } }
  }
  /** Fetches an MMS that couldn't be downloaded. */
  fun download(m: CloudMessage) {
    val id = m.localId ?: return
    appScope.launch { MmsDownload.again(context.applicationContext, id) }
  }
  val canResend = !trash && !selecting && canAnswer(number) && conv?.canSend != false

  /** Now, or [at] a later time. */
  fun deliver(typed: String, body: String, at: Long?) {
    if (text.trim() == typed) text = "" // not what was written while it was being translated
    val sending = pictures.uris
    pictures.uris = emptyList()
    scope.launch {
      runCatching { if (at == null) Scheduled.sendNow(context, lineId, number, body, sending) else Scheduled.add(context, lineId, number, body, sending, at) }
        .onSuccess { if (at == null) loadedDraft = "" } // sending cleared the draft on the server
        .onFailure {
          Log.w("ConversationView", "Couldn't send", it)
          if (text.isBlank()) text = typed
          if (pictures.uris.isEmpty()) pictures.uris = sending
          Toast.makeText(context, "Couldn't send: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }
  }

  /** Takes back a text that hasn't gone out yet, into the field. */
  fun undo(s: ScheduledText) = scope.launch {
    val back = Scheduled.takeBack(context, s) ?: return@launch
    val typed = Cloud.sentTranslations.typedFor(s.body) ?: s.body
    text = listOf(typed, text).filter { it.isNotBlank() }.joinToString("\n")
    pictures.uris = back + pictures.uris
  }

  fun send(at: Long? = null) {
    val typed = text.trim()
    if (translation != null && typed.isNotEmpty()) translation.send(typed) { deliver(typed, it, at) } else deliver(typed, typed, at)
  }
  var choosingTime by rememberSaveable { mutableStateOf(false) }
  if (choosingTime) SendLater(onPick = { choosingTime = false; send(it) }, onDismiss = { choosingTime = false })

  if (translation != null) SendDialog(translation) { if (pictures.uris.isEmpty() && canReceive(number)) smsNote(it) else null }

  var sheet by rememberSaveable { mutableStateOf<ChatPage?>(null) }
  sheet?.let { ChatSheet(lineId, addressKey, number, title, it, onClose = { sheet = null }, onBlocked = onClose) }
  var reminding by remember { mutableStateOf<CloudMessage?>(null) }
  reminding?.let { m -> RemindSheet(Reminder(addressKey, m.date, lineId, number, shown(m), 0), reminders[m.date]) { reminding = null } }
  // With two SIM cards the field says which one an answer goes from.
  val sim by produceState<String?>(null, messages.lastOrNull()?.id, look.sim, prefs.answerSim) {
    if (lineId == PHONE) value = withContext(Dispatchers.IO) {
      val sims = SimLines.discover(context)
      if (sims.size < 2) null else Cloud.answerSim(context, lineId, addressKey).let { id -> sims.firstOrNull { it.subId == id } }?.title()
    }
  }

  val body: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier) {
      if (!trash) {
        val translate = rememberFeature(Translating, onSetUp) { translation?.translate() }
        if (translation != null) TranslateBar(translation, what = "conversation", contact = title, onSettings = onSettings, onTranslate = translate)
        else OfferTranslation(received, contact, translate)
      }
      PinchForSize(prefs.textSize, PrefsStore.TEXT_SIZES, PrefsStore::showTextSize, onDone = { PrefsStore.change { it } }, Modifier.weight(1f).fillMaxWidth()) {
      if (error != null && thread == null) {
        Text("Can't load this conversation: $error", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
      }
      LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        items(scheduled.asReversed(), key = { "s${it.id}" }) { s -> if (Scheduled.isSoon(s)) SoonBubble(s, onUndo = { undo(s) }) else ScheduledBubble(s, onOpen = if (selecting) null else ({ opened = s })) }
        items(pending.asReversed(), key = { "p" + it.id }) { p ->
          val typed = Cloud.sentTranslations.typedFor(p.body)
          Bubble(typed ?: p.body, p.createdAt, fromMe = true, sent = p.body.takeIf { typed != null }, state = p.status.takeIf { it == "failed" } ?: "sending",
            note = if (p.status == "failed") "Not sent: ${p.error ?: "unknown"}" else if (conv?.lineOnline == false) "Waiting for the phone" else null,
            links = !selecting,
            attachments = p.attachments,
            onResend = if (canResend && p.status == "failed" && p.attachments.isEmpty()) ({ resend(p.body) }) else null)
        }
        items(messages.asReversed(), key = { it.id }) { m ->
          Bubble(shown(m), m.date, m.fromMe, sent = m.text.takeIf { m.fromMe && it != shown(m) }, state = m.status, note = if (m.status == "failed") "Not sent" else reminders[m.date]?.let { "Reminder ${formatTime(context, it.at)}" },
            links = !selecting,
            sender = m.sender?.takeIf { !m.fromMe }?.let { contactName(it) },
            attachments = m.attachments,
            fetch = m.fetch,
            onDownload = if (m.fetch == Fetch.Waiting && !trash && !selecting) ({ download(m) }) else null,
            onResend = if (canResend && m.status == "failed") resend(m) else null,
            selected = selection.tick(m.id),
            onClick = if (selecting) ({ selection.toggle(m.id) }) else null,
            // A selected message leaves the long-press to its text (the selection handles); tap deselects.
            onLongClick = if (m.id in selection) null else ({ selection.toggle(m.id) }))
        }
      }
      if (translation != null) TranslatingPill(translation.busy || translation.outgoing?.asks == false, Modifier.fillMaxWidth())
      }
      if (trash || selecting) return@Column
      if (!canAnswer(number)) NoReplies(title)
      else if (conv?.canSend == false) {
        Text("You can read this line but not send from it.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else {
        MessageComposer(
          text, { text = it }, if (conv?.lineOnline == false) "Message (sends when that phone is back)" else sim?.let { "Message from $it" } ?: "Message",
          onSend = { send() },
          enterSends = prefs.enterSends,
          onHoldSend = { choosingTime = true },
          emoji = true,
          onAttach = pictures.pick,
          attached = if (pictures.uris.isEmpty()) null else ({ PickedRow(pictures, Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) }),
        )
      }
    }
  }

  val unreadAction = { act("Mark unread", true) { Cloud.setState(context, lineId, addressKey, StateRequest(read = false)) } }
  val archiveAction = { act("Archive", true) { Cloud.setState(context, lineId, addressKey, StateRequest(archived = conv?.archived != true)) } }
  val starAction = { act("Star", false) { Cloud.setState(context, lineId, addressKey, StateRequest(starred = conv?.starred != true)) } }
  val pinAction = { act("Pin", false) { Cloud.setState(context, lineId, addressKey, StateRequest(pinned = conv?.pinned != true)) } }
  val spamAction = { act("Spam", true) { Cloud.setSpam(context, lineId, addressKey, messages.none { it.spam }) } }
  val deleteAction = { act(if (trash) "Restore" else "Delete", true) { Cloud.setTrashed(context, lineId, addressKey, !trash) } }

  Scaffold(
    topBar = {
      if (selecting) SelectionTopBar(selection) else CocoTopBar(
        title,
        onBack = onClose,
        subtitle = subtitle,
        onTitle = if (trash) null else ({ sheet = ChatPage.All }),
        titleAction = "Colour, sound and more",
        actions = {
          CallButton(number)
          StarButton(conv?.starred == true, starAction)
          var menu by remember { mutableStateOf(false) }
          IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
          DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val item = @Composable { label: String, onClick: () -> Unit ->
              DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onClick() })
            }
            if (!trash) {
              item(if (conv?.pinned == true) "Unpin" else "Pin", pinAction)
              item(if (conv?.archived == true) "Move to inbox" else "Archive", archiveAction)
              item("Mark unread", unreadAction)
              item(if (look.isMuted()) "Muted" else "Mute") { sheet = ChatPage.Mute }
            }
            if (conv?.canOrganize != false) {
              if (!trash) item(if (messages.any { it.spam }) "Not spam" else "Report spam", spamAction)
              item(if (trash) "Restore" else "Delete", deleteAction)
            }
          }
        },
      )
    },
    bottomBar = {
      if (selecting) {
        val chosen = messages.filter { it.id in selection }
        SelectionBar(
          listOfNotNull(
            SelectionAction("Copy", Icons.Outlined.ContentCopy, enabled = chosen.any { it.text.isNotBlank() }) {
              val clip = context.getSystemService(ClipboardManager::class.java)
              clip.setPrimaryClip(ClipData.newPlainText("Messages", chosen.map { shown(it) }.filter { it.isNotBlank() }.joinToString("\n")))
              Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
              selection.clear()
            },
            selection.allAction(messages.map { it.id }),
            if (trash) null else SelectionAction("Remind me", Icons.Outlined.NotificationAdd, enabled = chosen.size == 1) {
              reminding = chosen.single()
              selection.clear()
            },
            translation?.let { t ->
              SelectionAction("Retranslate", Icons.Outlined.Translate, rare = true, enabled = chosen.any { !it.fromMe && it.text.isNotBlank() }) {
                t.retranslate(chosen.filter { !it.fromMe && it.text.isNotBlank() }.map { it.text })
                selection.clear()
              }
            },
          ),
        )
      }
    },
  ) { padding ->
    // Behind the text field too, and it stays as it is when the keyboard comes.
    OnBackground(look.background ?: prefs.background, Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
      body(Modifier.padding(bottom = padding.calculateBottomPadding()).consumeWindowInsets(padding).fillMaxSize().imePadding())
    }
  }
}

/** The translate bar on a phone without a server: it asks the same, and [onTranslate] introduces what it takes. */
@Composable
private fun OfferTranslation(received: List<String>, contact: String, onTranslate: () -> Unit) {
  var closed by rememberSaveable(contact) { mutableStateOf(false) }
  val settings by Cloud.translation.settings.collectAsStateWithLifecycle()
  val language = remember(received) { LanguageDetector.dominant(received) } ?: return
  if (closed || settings.decide(language, contact) == Decision.Hidden) return
  TranslateOffer(language, onTranslate, onDismiss = { closed = true })
}

/**
 * Keeps the end of a conversation (item 0 of its reversed [list]) in sight when the [newest] message changes: always for
 * one of [mine], for theirs only if the end was in sight. Otherwise a list stays with the message it showed.
 */
@Composable
fun ShowNewest(list: LazyListState, newest: Any?, mine: Boolean) {
  // An effect, before the list is laid out with the new message: it still knows where it was.
  DisposableEffect(list, newest) {
    if (mine || list.firstVisibleItemIndex == 0) list.requestScrollToItem(0)
    onDispose {}
  }
}

/** Calls the contact: opens the phone's dialer with the number. Not for a sender name or a group. */
@Composable
fun CallButton(number: String) {
  if (!canReceive(number)) return
  val context = LocalContext.current
  IconButton(onClick = {
    try {
      context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    } catch (e: ActivityNotFoundException) {
      Toast.makeText(context, "This phone can't call", Toast.LENGTH_LONG).show()
    }
  }) { Icon(Icons.Outlined.Call, "Call") }
}

/** In place of the composer, where the other side is a sender name. */
@Composable
fun NoReplies(name: String) =
  Text(
    "$name is a sender name, not a phone number, so it can't get replies.",
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )

/** What a text costs to send, when that is more than one SMS (letters outside the Latin alphabet fit only 70 in one). */
fun smsNote(text: String): String? = SmsMessage.calculateLength(text, false)[0].takeIf { it > 1 }?.let { "Goes out as $it SMS" }

/**
 * What became of a message of one's own, by its time: a clock while it waits, a tick once it went out, two once it is on the other phone. [state] is in the server's words, or
 * "scheduled".
 */
@Composable
private fun StateMark(state: String, tint: Color) {
  val (icon, says) = when (state) {
    "sent" -> Icons.Outlined.Check to "Sent"
    "delivered" -> Icons.Outlined.DoneAll to "Delivered"
    "failed" -> Icons.Outlined.ErrorOutline to "Not sent"
    "scheduled" -> Icons.Outlined.Schedule to "Scheduled"
    else -> Icons.Outlined.Schedule to "Sending"
  }
  Icon(icon, says, Modifier.size(15.dp), tint = tint)
}

/**
 * One message: theirs on a quiet grey at the left, yours on the accent at the right, one that couldn't be sent outlined in the
 * error colour, with a button to send it again ([onResend]). One that waits [undoIn] more seconds can be taken back ([onUndo]). In a group [sender] stands above. An MMS that isn't here yet says so ([fetch]), with [onDownload]. [links] can be opened and copied. [sent] is what really went out, when [body] is what was typed before translating. [state] is what became of one's own ([StateMark]), [note] says more about it. In selection mode [selected] is true or false (a tick circle at the row's start), otherwise null.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Bubble(
  body: String,
  date: Long,
  fromMe: Boolean,
  time: String? = null,
  sent: String? = null,
  state: String? = null,
  note: String? = null,
  links: Boolean = true,
  sender: String? = null,
  attachments: List<Attachment> = emptyList(),
  fetch: Fetch? = null,
  onDownload: (() -> Unit)? = null,
  onResend: (() -> Unit)? = null,
  undoIn: Int? = null,
  onUndo: () -> Unit = {},
  selected: Boolean? = null,
  onClick: (() -> Unit)? = null,
  onLongClick: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  val scheme = MaterialTheme.colorScheme
  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  val shape = when (prefs.bubbles) {
    BubbleShape.Round -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (fromMe) 18.dp else 6.dp, bottomEnd = if (fromMe) 6.dp else 18.dp)
    BubbleShape.Even -> RoundedCornerShape(20.dp)
    BubbleShape.Square -> RoundedCornerShape(5.dp)
  }
  val density = LocalDensity.current
  val textSize = remember(density, prefs.textSize) { Density(density.density, density.fontScale * prefs.textSize) }
  val failed = state == "failed"
  val mine = fromMe && !failed
  val fill = if (mine) CocoTheme.colors.mine else if (LocalOnBackground.current) CocoTheme.colors.card else CocoTheme.colors.quiet
  val ink = if (mine) CocoTheme.colors.onMine else scheme.onSurface
  val faint = if (mine) CocoTheme.colors.onMine else scheme.onSurfaceVariant
  val edge = when {
    failed -> scheme.error
    selected == true -> scheme.primary
    else -> Color.Transparent
  }
  // A selected message is tinted across the row; its text can then be selected (long-press again: the two handles).
  val row = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
    .background(if (selected == true) scheme.primary.copy(alpha = 0.10f) else Color.Transparent)
    .let { if (onClick != null || onLongClick != null) it.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick) else it }
  Row(row, verticalAlignment = Alignment.CenterVertically) {
    if (selected != null) TickBox(selected, Modifier.padding(start = 4.dp, end = 10.dp))
    Box(Modifier.weight(1f), contentAlignment = if (fromMe) Alignment.CenterEnd else Alignment.CenterStart) {
      CompositionLocalProvider(LocalContentColor provides ink, LocalDensity provides textSize) { Column(Modifier.widthIn(max = 310.dp * maxOf(1f, prefs.textSize)).background(fill, shape).border(1.dp, edge, shape).padding(horizontal = 14.dp, vertical = 9.dp)) {
        if (sender != null) Text(sender, color = faint, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 3.dp))
        attachments.forEach { a -> Box(Modifier.padding(bottom = 6.dp)) { AttachmentView(a, onClick, onLongClick) } }
        if (fetch != null) Text(fetch.text, color = faint)
        if (body.isEmpty()) Unit else if (selected == true) SelectionContainer { Text(body) } else LinkText(body, active = links)
        if (sent != null) Text(sent, color = faint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 3.dp))
        val ends = if (failed) scheme.error else faint
        Row(Modifier.padding(top = 3.dp).align(if (fromMe) Alignment.End else Alignment.Start), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
          Text((time ?: formatTime(context, date)) + (note?.let { " · $it" } ?: ""), Modifier.weight(1f, fill = false), color = ends, style = MaterialTheme.typography.labelSmall)
          if (fromMe && state != null) StateMark(state, ends)
        }
        if (onDownload != null) SecondaryButton(onClick = onDownload, modifier = Modifier.padding(top = 6.dp), icon = Icons.Outlined.Download) { Text("Download") }
        if (onResend != null) SecondaryButton(onClick = onResend, modifier = Modifier.padding(top = 6.dp).align(Alignment.End), icon = Icons.Outlined.Refresh) { Text("Send again") }
        if (undoIn != null) SecondaryButton(onClick = onUndo, modifier = Modifier.padding(top = 6.dp).align(Alignment.End), icon = Icons.AutoMirrored.Outlined.Undo) { Text("Undo ($undoIn)") }
      } }
    }
  }
}

package app.coco.messenger

import app.coco.messenger.data.Attachment
import app.coco.messenger.data.Fetch
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.contactName
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.core.items.CocoItem
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoPeekActivity
import app.coco.core.ui.LockGate
import app.coco.messenger.ui.screens.ChatLooks
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.ThreadResponse
import app.coco.messenger.cloud.canAnswer
import app.coco.messenger.notify.SmsRef
import app.coco.messenger.ui.screens.Bubble
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Messenger's Peek (core:ui CocoPeekActivity: header, reply field and action bar are the same as mail's): the end of
 * the conversation. It draws from memory at once, then the disk cache and this phone's SMS, then the server.
 */
class PeekActivity : CocoPeekActivity() {
  override val brand: CocoBrand = MessengerBrand

  override fun canReply(item: CocoItem) = canAnswer(SmsRef.of(this, item).address)

  @Composable
  override fun ColumnScope.Body(item: CocoItem) {
    val context = LocalContext.current
    val ref = remember(item) { SmsRef.of(context, item) }
    val looks by Cloud.looks.collectAsStateWithLifecycle()
    LockGate(small = true) { ChatLooks(looks[ref.addressKey]) { ConversationTail(ref, item) } }
  }
}

/** One bubble of the tail. */
private data class TailMessage(
  val id: String,
  val body: String,
  val date: Long,
  val fromMe: Boolean,
  val state: String? = null,
  val sender: String? = null,
  val attachments: List<Attachment> = emptyList(),
  val fetch: Fetch? = null,
)

/** How many of the last messages Peek shows. */
private const val TAIL = 30

/** The last messages of the conversation, newest at the bottom; the notified one is there even before anything loads. */
@Composable
private fun ConversationTail(r: SmsRef, item: CocoItem) {
  val context = LocalContext.current
  val notified = remember(item) { TailMessage(item.id, item.snippet, item.date, item.fromMe) }
  fun withNotified(list: List<TailMessage>): List<TailMessage> =
    if (list.any { it.id == notified.id || (it.date == notified.date && it.body == notified.body) }) list
    else (list + notified).sortedBy { it.date }
  fun fromCloud(t: ThreadResponse?) = t?.messages?.map { TailMessage(it.id, it.text, it.date, it.fromMe, it.status, it.sender, it.attachments, it.fetch) }

  var messages by remember(item) {
    mutableStateOf(withNotified(fromCloud(Cloud.memorySnapshot(r.line, r.addressKey)).orEmpty()))
  }
  LaunchedEffect(item) {
    if (r.line != PHONE) withContext(Dispatchers.IO) { fromCloud(Cloud.localSnapshot(context, r.line, r.addressKey, r.address)) }?.let { messages = withNotified(it) }
    Cloud.screens.whileShown {
      val fresh = Cloud.thread(context, r.line, r.addressKey, r.address)
      withContext(Dispatchers.IO) { fromCloud(Cloud.mergeLocal(context, fresh, r.line, r.addressKey, r.address)) }?.let { messages = withNotified(it) }
    }
  }

  LazyColumn(
    modifier = Modifier.fillMaxWidth(),
    reverseLayout = true,
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    items(messages.takeLast(TAIL).asReversed(), key = { it.id }) { m -> Bubble(m.body, m.date, m.fromMe, state = m.state, sender = m.sender?.takeIf { !m.fromMe }?.let { contactName(it) }, attachments = m.attachments, fetch = m.fetch) }
  }
}

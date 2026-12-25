package app.coco.messenger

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
import app.coco.core.items.ItemAction
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoPeekActivity
import app.coco.core.ui.PeekActions
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.ThreadResponse
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.data.SmsRepository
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

  /** Archive is a cloud state: not for a conversation only this phone has (signed out). */
  override fun actions(item: CocoItem): List<ItemAction> =
    if (inCloud(SmsRef.of(this, item))) PeekActions.DEFAULT else PeekActions.DEFAULT - ItemAction.Archive

  override fun canReply(item: CocoItem) = canReceive(SmsRef.of(this, item).address)

  @Composable
  override fun ColumnScope.Body(item: CocoItem) {
    val context = LocalContext.current
    val ref = remember(item) { SmsRef.of(context, item) }
    ConversationTail(ref, item)
  }
}

private fun inCloud(r: SmsRef) = r.lineId >= 0 && Cloud.registered.value

/** One bubble of the tail. */
private data class TailMessage(val id: String, val body: String, val date: Long, val fromMe: Boolean)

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
  fun fromCloud(t: ThreadResponse?) = t?.messages?.map { TailMessage(it.id, it.body, it.date, it.fromMe) }

  var messages by remember(item) {
    mutableStateOf(withNotified(if (inCloud(r)) fromCloud(Cloud.memorySnapshot(r.lineId, r.addressKey)).orEmpty() else emptyList()))
  }
  LaunchedEffect(item) {
    if (inCloud(r)) {
      withContext(Dispatchers.IO) { fromCloud(Cloud.localSnapshot(context, r.lineId, r.addressKey, r.address)) }?.let { messages = withNotified(it) }
      runCatching { Cloud.thread(context, r.lineId, r.addressKey) }.getOrNull()?.let { fresh ->
        withContext(Dispatchers.IO) { fromCloud(Cloud.mergeLocal(context, fresh, r.lineId, r.addressKey, r.address)) }?.let { messages = withNotified(it) }
      }
    } else if (r.threadId >= 0) {
      SmsRepository(context).observeThread(r.threadId).collect { list ->
        messages = withNotified(list.map { TailMessage(item.id.substringBefore(':') + ":" + it.id, it.body, it.date, !it.isIncoming) })
      }
    }
  }

  LazyColumn(
    modifier = Modifier.fillMaxWidth(),
    reverseLayout = true,
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    items(messages.takeLast(TAIL).asReversed(), key = { it.id }) { m -> Bubble(m.body, m.date, m.fromMe) }
  }
}

package app.coco.core.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.core.calendar.Calendar
import app.coco.core.common.CocoTime
import app.coco.core.common.OneTimeCode
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemJson
import app.coco.core.items.text
import app.coco.core.items.whoName
import app.coco.core.push.CocoActions
import app.coco.core.push.CocoNotifier
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Which buttons Peek's bar shows, in order (docs/SHARED.md §5). */
object PeekActions {
  val DEFAULT = listOf(ItemAction.MarkRead, ItemAction.Archive, ItemAction.Spam, ItemAction.Delete, ItemAction.CopyCode, ItemAction.Share, ItemAction.Open)

  /** [wanted] without what can't be shown: Copy code only with a code in the text; Reply and Peek are not buttons. */
  fun visible(wanted: List<ItemAction>, item: CocoItem): List<ItemAction> {
    val hasCode = OneTimeCode.find(item.text) != null
    return wanted.distinct().filter { a ->
      when (a) {
        ItemAction.Reply, ItemAction.Peek -> false
        ItemAction.CopyCode -> hasCode
        else -> true
      }
    }
  }

  fun label(a: ItemAction): String = when (a) {
    ItemAction.MarkRead -> "Read"
    ItemAction.CopyCode -> "Copy"
    else -> a.name
  }

  fun icon(a: ItemAction): ImageVector = when (a) {
    ItemAction.MarkRead -> Icons.Outlined.DoneAll
    ItemAction.Archive -> Icons.Outlined.Archive
    ItemAction.Spam -> Icons.Outlined.Report
    ItemAction.Delete -> Icons.Outlined.Delete
    ItemAction.CopyCode -> Icons.Outlined.ContentCopy
    ItemAction.Share -> Icons.Outlined.Share
    ItemAction.Open -> Icons.AutoMirrored.Outlined.OpenInNew
    ItemAction.Reply -> Icons.AutoMirrored.Outlined.Send
    ItemAction.Peek -> Icons.AutoMirrored.Outlined.OpenInNew
  }
}

/**
 * Peek, the same screen in every app: a card anchored at the bottom over whatever is on screen, opened from a
 * notification without opening the app. It reads the [CocoItem] from the intent ([CocoNotifier.EXTRA_ITEM]) and
 * draws at once: the header (who, title, container, time), the app's [Body] in the middle, an optional reply field,
 * and the quick-action bar at the very bottom. Every button goes through the shared engine ([CocoActions]) and so
 * the app's `ItemActions`, like the notification's buttons.
 *
 * Manifest: `Theme.Coco.Peek`, `excludeFromRecents`, `taskAffinity=""`, `launchMode="singleInstance"`, so closing
 * it returns to where you were. Tapping outside the card closes it.
 */
abstract class CocoPeekActivity : ComponentActivity() {
  protected abstract val brand: CocoBrand

  /** At most this fraction of the screen height. */
  protected open val maxHeightFraction: Float = 0.7f

  /** The middle of the card (mail: the message; messenger: the end of the conversation). Draw from [item] first. */
  @Composable
  protected abstract fun ColumnScope.Body(item: CocoItem)

  /** The calendar dates are shown in first, the other beside it (null: Gregorian only). */
  protected open val calendar: Calendar? = null

  /** The bar's buttons; [PeekActions.visible] drops those that can't apply. */
  protected open fun actions(item: CocoItem): List<ItemAction> = PeekActions.DEFAULT

  /** Show the reply field. */
  protected open fun canReply(item: CocoItem): Boolean = true

  private var item by mutableStateOf<CocoItem?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (!read(intent)) return finish()
    setContent {
      CocoTheme(brand) {
        val it = item ?: return@CocoTheme
        PeekScaffold(onDismiss = ::finish, maxHeightFraction = maxHeightFraction) {
          // A new notification's Peek replacing this one starts clean (reply text, scroll).
          key(it.key) { PeekCard(it, actions(it), canReply(it)) }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    read(intent)
  }

  private fun read(i: Intent?): Boolean {
    val decoded = ItemJson.decode(i?.getStringExtra(CocoNotifier.EXTRA_ITEM)) ?: return false
    item = decoded
    return true
  }

  /** Runs [action] (with the reply [text]) and closes: what's done on the server finishes after the card is gone. */
  protected fun act(item: CocoItem, action: ItemAction, text: String? = null) {
    CocoActions.launch(this, item, action, text, fromPeek = true)
    finish()
  }

  @Composable
  private fun ColumnScope.PeekCard(item: CocoItem, wanted: List<ItemAction>, canReply: Boolean) {
    PeekHeader(item, calendar, onClose = ::finish)
    Column(Modifier.weight(1f, fill = false).fillMaxWidth()) { Body(item) }
    if (canReply) PeekReply(onSend = { act(item, ItemAction.Reply, it) })
    PeekActionBar(PeekActions.visible(wanted, item).map { a -> PeekAction(PeekActions.label(a), PeekActions.icon(a)) { act(item, a) } })
  }
}

/** A button in Peek's action bar. */
data class PeekAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/** The dimmed backdrop (tap to close) and the rounded card at the bottom. */
@Composable
fun PeekScaffold(onDismiss: () -> Unit, maxHeightFraction: Float = 0.7f, content: @Composable ColumnScope.() -> Unit) {
  val maxHeight = LocalConfiguration.current.screenHeightDp.dp * maxHeightFraction
  Box(
    Modifier.fillMaxSize().clickableNoRipple(onDismiss).safeDrawingPadding().imePadding().padding(horizontal = 10.dp, vertical = 16.dp),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.background,
      border = BorderStroke(1.dp, CocoTheme.colors.divider),
      shadowElevation = 12.dp,
      // swallow taps so only the backdrop closes it
      modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight).clickableNoRipple {},
    ) {
      Column(Modifier.fillMaxWidth(), content = content)
    }
  }
}

/** Who and when, the title (unless it only repeats who), the container; a one-time code big under it. */
@Composable
fun PeekHeader(item: CocoItem, calendar: Calendar?, onClose: () -> Unit) {
  val context = LocalContext.current
  val who = item.whoName.ifBlank { item.title }
  val code = remember(item) { OneTimeCode.find(item.text) }
  Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    CocoAvatar(who)
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
      Row {
        Text(who, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).alignByBaseline())
        Text(
          CocoTime.short(context, item.date, calendar),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 12.dp).alignByBaseline(),
        )
      }
      if (item.title.isNotBlank() && item.title != item.who) {
        Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
      if (item.containerName.isNotBlank()) {
        Text(item.containerName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") }
  }
  if (code != null) {
    SelectionContainer {
      Text(
        code,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 22.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 68.dp, bottom = 10.dp),
      )
    }
  }
  HorizontalDivider()
}

/** The reply field above the action bar. */
@Composable
fun PeekReply(onSend: (String) -> Unit) {
  var text by rememberSaveable { mutableStateOf("") }
  HorizontalDivider()
  MessageComposer(text, { text = it }, "Reply", onSend = { onSend(text.trim()) })
}

/** Icon buttons with labels under them, evenly spread along the bottom of the card. */
@Composable
fun PeekActionBar(actions: List<PeekAction>) {
  if (actions.isEmpty()) return
  HorizontalDivider()
  Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
    actions.forEach { a ->
      Column(
        Modifier.weight(1f).clickableNoRipple(a.onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Icon(a.icon, contentDescription = null, modifier = Modifier.padding(bottom = 4.dp).size(22.dp))
        BarLabel(a.label)
      }
    }
  }
}

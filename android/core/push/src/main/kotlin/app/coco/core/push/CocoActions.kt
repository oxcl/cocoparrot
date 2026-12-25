package app.coco.core.push

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.coco.core.common.OneTimeCode
import app.coco.core.common.copyToClipboard
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.items.ItemJson
import app.coco.core.items.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What an action does on the phone itself, around the app's [ItemActions]. Android's is [AndroidActionEffects]. */
interface ActionEffects {
  fun copy(code: String)
  fun share(item: CocoItem)
  fun open(item: CocoItem)
  fun peek(item: CocoItem)

  /** The action is done, or as good as done: the thread's notification goes. */
  fun done(item: CocoItem, action: ItemAction)

  /** The app's part failed: the notification comes back saying so. */
  fun failed(item: CocoItem, action: ItemAction, error: Exception)
}

/**
 * Routes one [ItemAction] (docs/SHARED.md §5): Copy code, Share, Open and Peek happen on the phone ([ActionEffects]);
 * Reply, Mark read, Archive, Spam and Delete are the app's [ItemActions] (off the main thread). The notification goes at
 * once, before the server knows, and comes back with the error if it fails; only a reply waits until it is really sent.
 */
class ItemActionRouter(
  private val context: Context,
  private val actions: ItemActions,
  private val effects: ActionEffects,
) {
  /** True when the action was carried out. */
  suspend fun run(item: CocoItem, action: ItemAction, text: String? = null): Boolean {
    when (action) {
      ItemAction.CopyCode -> {
        val code = OneTimeCode.find(item.text) ?: return false
        effects.copy(code)
        effects.done(item, action)
        return true
      }
      ItemAction.Share -> return true.also { effects.share(item) }
      ItemAction.Peek -> return true.also { effects.peek(item) }
      ItemAction.Open -> {
        effects.open(item)
        effects.done(item, action)
        return true
      }
      ItemAction.Reply -> if (text.isNullOrBlank()) return false
      ItemAction.MarkRead, ItemAction.Archive, ItemAction.Spam, ItemAction.Delete -> Unit
    }
    val waits = action == ItemAction.Reply
    if (!waits) effects.done(item, action)
    return try {
      withContext(Dispatchers.IO) { actions.perform(context, item, action, text?.trim()) }
      if (waits) effects.done(item, action)
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      effects.failed(item, action, e)
      false
    }
  }
}

/** The engine every notification button and every Peek button goes through. */
object CocoActions {
  /** Outlives the receiver and Peek (which closes at once); starts on the main thread so activities open in the tap. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  suspend fun run(context: Context, item: CocoItem, action: ItemAction, text: String? = null, fromPeek: Boolean = false): Boolean {
    val app = CocoNotifier.app(item.app) ?: return false
    return ItemActionRouter(context.applicationContext, app.actions, AndroidActionEffects(context, app, fromPeek)).run(item, action, text)
  }

  /** Runs [action] in [scope]: what's on the phone (copy, share, open) happens before this returns. */
  fun launch(context: Context, item: CocoItem, action: ItemAction, text: String? = null, fromPeek: Boolean = true): Job =
    scope.launch { run(context, item, action, text, fromPeek) }

  /** Words for toasts and errors. */
  internal fun verb(action: ItemAction) = when (action) {
    ItemAction.Reply -> "send the reply"
    ItemAction.MarkRead -> "mark as read"
    ItemAction.Archive -> "archive"
    ItemAction.Spam -> "move to spam"
    ItemAction.Delete -> "delete"
    else -> action.name.lowercase()
  }

  internal fun doneText(action: ItemAction) = when (action) {
    ItemAction.Reply -> "Sent"
    ItemAction.MarkRead -> "Marked read"
    ItemAction.Archive -> "Archived"
    ItemAction.Spam -> "Moved to spam"
    ItemAction.Delete -> "Deleted"
    else -> null
  }
}

/** Clipboard, share sheet, activities, the notification, and a toast for what was done from Peek. */
class AndroidActionEffects(private val context: Context, private val app: ItemApp, private val fromPeek: Boolean) : ActionEffects {
  private val appContext = context.applicationContext

  private fun start(intent: Intent) {
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }

  private fun toast(text: String, long: Boolean = false) = Handler(Looper.getMainLooper()).post {
    Toast.makeText(appContext, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
  }

  override fun copy(code: String) = copyToClipboard(appContext, code)

  override fun share(item: CocoItem) = start(
    Intent.createChooser(
      Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, item.title).putExtra(Intent.EXTRA_TEXT, item.text),
      "Share",
    ),
  )

  override fun open(item: CocoItem) = start(app.actions.openIntent(context, item))

  override fun peek(item: CocoItem) = start(CocoNotifier.peekIntent(context, app, item))

  override fun done(item: CocoItem, action: ItemAction) {
    CocoNotifier.cancel(appContext, item)
    if (fromPeek) CocoActions.doneText(action)?.let { toast(it) }
  }

  override fun failed(item: CocoItem, action: ItemAction, error: Exception) {
    val text = "Couldn't ${CocoActions.verb(action)}: ${error.message ?: error.javaClass.simpleName}"
    // A newer message that came meanwhile keeps its notification; then only a toast says what failed.
    val covered = CocoNotifier.newest(appContext, item.thread).let { it != null && it.id != item.id }
    if (!covered) CocoNotifier.show(appContext, item, error = text)
    if (fromPeek || covered) toast(text, long = true)
  }
}

/** Every notification button of every app (declared in core:push's manifest); the app's part is its [ItemActions]. */
class CocoActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val item = ItemJson.decode(intent.getStringExtra(CocoNotifier.EXTRA_ITEM)) ?: return
    val action = CocoNotifier.actionOf(intent.action) ?: return
    val text = CocoNotifier.replyText(intent)
    val pending = goAsync()
    CocoActions.scope.launch {
      try {
        CocoActions.run(context.applicationContext, item, action, text, fromPeek = false)
      } finally {
        pending.finish()
      }
    }
  }
}

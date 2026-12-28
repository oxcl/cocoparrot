package app.coco.core.push

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.coco.core.common.OneTimeCode
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.items.ItemJson
import app.coco.core.items.text
import app.coco.core.items.whoName
import java.util.concurrent.ConcurrentHashMap

/**
 * One app's part of the shared notifications (docs/SHARED.md §5): its [CocoItem.app], channel, look, Peek screen
 * (a core:ui `CocoPeekActivity`) and [ItemActions]. Installed once in `Application.onCreate` with [CocoNotifier.install].
 */
class ItemApp(
  val app: String,
  /** The product's name ("Coco Mail"): the title of notices. */
  val name: String,
  val channel: String,
  val channelName: String,
  /** The title when the server left the sender out (previews off). */
  val fallbackTitle: String,
  val smallIcon: Int,
  val actions: ItemActions,
  val peek: Class<out Activity>,
  val color: Int = 0,
  /** A chat (messaging style, the thread's last messages) rather than one item with its text (big-text style). */
  val conversation: Boolean = false,
  /** Whether an item can be answered at all: without it there is no Reply. */
  val canReply: (CocoItem) -> Boolean = { true },
  val category: String = NotificationCompat.CATEGORY_MESSAGE,
  /** What a tap on a notice opens; without it, the app as it was. */
  val openNotice: ((Context) -> Intent)? = null,
  /** A channel of the thread's own, with its sound and vibration, where the person made one; null: the app's. */
  val channelOf: (Context, CocoItem) -> String? = { _, _ -> null },
  /** Whether a one-time code gets its button. */
  val copyCode: () -> Boolean = { true },
)

/**
 * Every Coco notification: one per thread (tag = [CocoItem.thread], updated in place), on the app's channel, with
 * the buttons of [buttons]. The buttons go to [CocoActionReceiver] (Reply, Mark read, Copy code) or open Peek.
 */
object CocoNotifier {
  private const val TAG = "CocoNotifier"

  /** Every notification has this id; the thread is its tag. */
  const val NOTIFICATION_ID = 1

  /** The [CocoItem] JSON ([ItemJson]) in notification, receiver and Peek intents. */
  const val EXTRA_ITEM = "coco_item"

  internal const val KEY_REPLY = "coco_reply_text"
  /** On a posted notification (beside [EXTRA_ITEM], its newest item): it says that an action failed. */
  private const val EXTRA_FAILED = "coco_failed"
  internal const val ACTION_PREFIX = "app.coco.item."

  /** How many earlier messages of a chat stay in its notification. */
  private const val CHAT_HISTORY = 5

  private val apps = ConcurrentHashMap<String, ItemApp>()

  fun install(context: Context, app: ItemApp) {
    register(app)
    channel(context, app.channel, app.channelName)
  }

  internal fun register(app: ItemApp) {
    apps[app.app] = app
  }

  fun app(name: String): ItemApp? = apps[name]

  fun channel(context: Context, id: String, name: String, importance: Int = NotificationManager.IMPORTANCE_HIGH) {
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id, name, importance))
  }

  fun canPost(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

  /**
   * The buttons of [item]'s notification. Android shows three at most: Reply, Mark read, Peek; when the text carries a
   * one-time code, Copy code takes Reply's place (nobody answers a code; Peek still has every action).
   * Without [canReply] there is no Reply, and without [copyCode] a text with a code is like any other.
   */
  fun buttons(item: CocoItem, canReply: Boolean = true, copyCode: Boolean = true): List<ItemAction> =
    if (copyCode && OneTimeCode.find(item.text) != null) listOf(ItemAction.CopyCode, ItemAction.MarkRead, ItemAction.Peek)
    else listOfNotNull(ItemAction.Reply.takeIf { canReply }, ItemAction.MarkRead, ItemAction.Peek)

  /**
   * Posts (or updates) the notification of [item]'s thread. [error] re-posts it, quietly, saying what failed (an
   * action from it or from Peek). [update] brings a changed text (its translation) to a message already showing:
   * quietly, and not at all if the user has dismissed it meanwhile (see [updateOf]).
   */
  @Synchronized
  fun show(context: Context, item: CocoItem, error: String? = null, update: Boolean = false) {
    val app = apps[item.app] ?: return Unit.also { Log.w(TAG, "No ItemApp installed for ${item.app}") }
    if (!canPost(context)) return
    val tag = item.thread
    var post = item
    var earlier: CocoItem? = null
    if (update) {
      val shown = shown(context, tag) ?: return
      val newest = ItemJson.decode(shown.extras.getString(EXTRA_ITEM))
      when (updateOf(newest, shown.extras.getBoolean(EXTRA_FAILED), item, app.conversation)) {
        Update.Drop -> return
        Update.Replace -> {}
        Update.Earlier -> {
          // The newer message stays on top; only the older one's line in the chat changes.
          if (NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown)?.messages.orEmpty().none { it.timestamp == item.date }) return
          post = newest ?: return
          earlier = item
        }
      }
    }
    post(context, app, post, error, update, earlier)
  }

  /** What an update carrying [item] may do to its thread's notification, whose newest item is [newest]. */
  internal fun updateOf(newest: CocoItem?, failed: Boolean, item: CocoItem, conversation: Boolean): Update = when {
    // An error about an action is not to be talked over.
    newest == null || failed -> Update.Drop
    newest.id == item.id -> Update.Replace
    // A newer message took its place meanwhile: a chat still shows the older one above it, anything else doesn't.
    conversation -> Update.Earlier
    else -> Update.Drop
  }

  internal enum class Update { Replace, Earlier, Drop }

  private fun post(context: Context, app: ItemApp, item: CocoItem, error: String?, update: Boolean, earlier: CocoItem?) {
    val tag = item.thread
    val title = item.whoName.ifBlank { item.title }.ifBlank { app.fallbackTitle }
    val text = error ?: (if (app.conversation) item.snippet else item.title).ifBlank { item.snippet }.ifBlank { item.containerName }
    val open = PendingIntent.getActivity(
      context, requestCode(tag, "open"),
      app.actions.openIntent(context, item).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), pendingIntentFlags(mutable = false),
    )
    val builder = NotificationCompat.Builder(context, app.channelOf(context, item) ?: app.channel)
      .setSmallIcon(app.smallIcon)
      .apply { if (app.color != 0) setColor(app.color) }
      .setContentTitle(title)
      .setContentText(text)
      .setSubText(item.containerName.ifBlank { null })
      .setWhen(item.date)
      .setShowWhen(true)
      .setCategory(app.category)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setContentIntent(open)
      .setAutoCancel(true)
      // a new item in the thread buzzes again; an error about an action doesn't
      .setOnlyAlertOnce(error != null || update)
      .setStyle(style(context, app, item, title, error, update, earlier))
      .addExtras(Bundle().apply { putString(EXTRA_ITEM, ItemJson.encode(item)); putBoolean(EXTRA_FAILED, error != null) })
    val code = OneTimeCode.find(item.text)
    buttons(item, app.canReply(item), app.copyCode()).forEach { builder.addAction(button(context, app, item, it, code)) }
    @Suppress("MissingPermission") // checked by canPost
    NotificationManagerCompat.from(context).notify(tag, NOTIFICATION_ID, builder.build())
  }

  /** A plain notification for a server notice (`kind=notice`), one per [notice] id; tapping it opens the app. */
  fun notice(context: Context, app: String, notice: String, message: String) {
    val a = apps[app] ?: apps.values.firstOrNull() ?: return
    if (!canPost(context) || message.isBlank()) return
    val launch = a.openNotice?.invoke(context) ?: context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    val builder = NotificationCompat.Builder(context, a.channel)
      .setSmallIcon(a.smallIcon)
      .apply { if (a.color != 0) setColor(a.color) }
      .setContentTitle(a.name)
      .setContentText(message)
      .setStyle(NotificationCompat.BigTextStyle().bigText(message))
      .setCategory(NotificationCompat.CATEGORY_STATUS)
      .setContentIntent(PendingIntent.getActivity(context, requestCode("notice:$notice", "open"), launch, pendingIntentFlags(mutable = false)))
      .setAutoCancel(true)
    @Suppress("MissingPermission") // checked by canPost
    NotificationManagerCompat.from(context).notify("notice:$notice", NOTIFICATION_ID, builder.build())
  }

  private fun style(context: Context, app: ItemApp, item: CocoItem, title: String, error: String?, update: Boolean, replaced: CocoItem?): NotificationCompat.Style? {
    if (error != null) return NotificationCompat.BigTextStyle().bigText(listOf(error, item.text).filter { it.isNotBlank() }.joinToString("\n\n"))
    if (!app.conversation) return item.text.takeIf { it.isNotBlank() }?.let { NotificationCompat.BigTextStyle().bigText(it) }
    // A chat: the messages already in this thread's notification, then the new one.
    val earlier = shown(context, item.thread)
      ?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
      ?.messages.orEmpty()
      .map { if (it.timestamp == replaced?.date) NotificationCompat.MessagingStyle.Message(replaced.snippet, it.timestamp, it.person) else it }
      .filterNot { it.timestamp == item.date && (update || it.text?.toString() == item.snippet) }
      .takeLast(CHAT_HISTORY)
    val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
    earlier.forEach { style.addMessage(it) }
    style.addMessage(item.snippet.ifBlank { app.fallbackTitle }, item.date, Person.Builder().setName(title).build())
    return style
  }

  private fun button(context: Context, app: ItemApp, item: CocoItem, action: ItemAction, code: String?): NotificationCompat.Action {
    val tag = item.thread
    return when (action) {
      ItemAction.Peek -> NotificationCompat.Action.Builder(
        0, "Peek",
        PendingIntent.getActivity(context, requestCode(tag, "peek"), peekIntent(context, app, item), pendingIntentFlags(mutable = false)),
      ).build()
      ItemAction.Reply -> NotificationCompat.Action.Builder(app.smallIcon, "Reply", broadcast(context, item, action, mutable = true))
        .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel("Reply").build())
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .setAllowGeneratedReplies(true)
        .setShowsUserInterface(false)
        .build()
      ItemAction.MarkRead -> NotificationCompat.Action.Builder(0, "Mark read", broadcast(context, item, action))
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
        .setShowsUserInterface(false)
        .build()
      ItemAction.CopyCode -> NotificationCompat.Action.Builder(0, "Copy ${code.orEmpty()}".trim(), broadcast(context, item, action))
        .setShowsUserInterface(false)
        .build()
      else -> NotificationCompat.Action.Builder(0, action.name, broadcast(context, item, action)).build()
    }
  }

  /** A broadcast to [CocoActionReceiver]; mutable only for the inline reply (the system fills in the text). */
  private fun broadcast(context: Context, item: CocoItem, action: ItemAction, mutable: Boolean = false): PendingIntent =
    PendingIntent.getBroadcast(context, requestCode(item.thread, action.name), actionIntent(context, item, action), pendingIntentFlags(mutable))

  fun actionIntent(context: Context, item: CocoItem, action: ItemAction): Intent =
    Intent(context, CocoActionReceiver::class.java).setAction(ACTION_PREFIX + action.name).putExtra(EXTRA_ITEM, ItemJson.encode(item))

  fun peekIntent(context: Context, app: ItemApp, item: CocoItem): Intent =
    Intent(context, app.peek)
      .putExtra(EXTRA_ITEM, ItemJson.encode(item))
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

  /** The [ItemAction] of a receiver intent's action. */
  internal fun actionOf(intentAction: String?): ItemAction? =
    intentAction?.takeIf { it.startsWith(ACTION_PREFIX) }?.let { a -> ItemAction.entries.firstOrNull { it.name == a.removePrefix(ACTION_PREFIX) } }

  /** Immutable unless the system must fill something in (RemoteInput); always replacing the extras of an older one. */
  internal fun pendingIntentFlags(mutable: Boolean) =
    PendingIntent.FLAG_UPDATE_CURRENT or (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)

  /** A stable request code for one button of one thread's notification. */
  internal fun requestCode(tag: String, slot: String): Int = "$tag/$slot".hashCode()

  /** The inline reply's text, if any. */
  fun replyText(intent: Intent): String? =
    RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

  fun cancel(context: Context, item: CocoItem) = cancelThread(context, item.thread)

  /** Clears [thread]'s notification; with [upTo], only if its newest item is not newer (read up to then elsewhere). */
  fun cancelThread(context: Context, thread: String, upTo: Long = Long.MAX_VALUE) {
    val nm = NotificationManagerCompat.from(context)
    if (upTo == Long.MAX_VALUE) return nm.cancel(thread, NOTIFICATION_ID)
    active(context).filter { it.tag == thread && it.notification.`when` <= upTo }.forEach { nm.cancel(it.tag, it.id) }
  }

  /** [thread]'s notification, if it is showing. */
  private fun shown(context: Context, thread: String): Notification? =
    active(context).firstOrNull { it.tag == thread && it.id == NOTIFICATION_ID }?.notification

  /** The newest item in [thread]'s notification, if it is showing. */
  fun newest(context: Context, thread: String): CocoItem? = ItemJson.decode(shown(context, thread)?.extras?.getString(EXTRA_ITEM))

  /** The app's notifications currently showing. */
  fun active(context: Context): List<StatusBarNotification> =
    runCatching { context.getSystemService(NotificationManager::class.java).activeNotifications.toList() }.getOrDefault(emptyList())
}

package app.coco.mail

import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.coco.core.auth.CocoAuth
import app.coco.core.common.TextCleanup
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.push.CocoNotifier
import app.coco.core.push.ItemApp
import app.coco.core.push.PushFollowUp
import app.coco.core.push.PushHandler
import kotlinx.coroutines.launch

/** True while MainActivity is visible; then /ws keeps the list fresh and we don't buzz with notifications. */
object AppForeground { @Volatile var on = false }

const val EXTRA_ACCOUNT = "open_account"
const val EXTRA_MESSAGE = "open_message"
const val EXTRA_FROM = "open_from"
const val EXTRA_SUBJECT = "open_subject"
const val EXTRA_DATE = "open_date"
const val MAIL_CHANNEL = "mail"

/** The app of mail's items (docs/SHARED.md §1). */
const val MAIL_APP = "mail"

/** Mail's part of the shared notifications (core:push): its channel, look, Peek and actions. */
fun mailItemApp() = ItemApp(
  app = MAIL_APP,
  name = MailBrand.appName,
  channel = MAIL_CHANNEL,
  channelName = "New mail",
  fallbackTitle = "New mail",
  smallIcon = R.drawable.ic_notification,
  actions = MailItemActions,
  peek = PeekActivity::class.java,
  category = NotificationCompat.CATEGORY_EMAIL,
)

/** Which message a mail item is: its id is "<accountId>:<messageId>" (docs/SHARED.md §1). */
data class MailRef(val account: Int, val message: String) {
  companion object {
    fun of(item: CocoItem): MailRef? {
      val account = item.id.substringBefore(':', "").toIntOrNull() ?: return null
      val message = item.id.substringAfter(':', "").takeIf { it.isNotEmpty() } ?: return null
      return MailRef(account, message)
    }
  }
}

/** Push from the mail server (core:push reads it): new mail is notified unless the app is open or signed out. */
object MailPush : PushHandler {
  override fun onRegistrationChanged(context: Context) = MailDelivery.register(context)

  /** The next request to the server finds out why (signed out: the account says so and everything ends). */
  override fun onDropped(context: Context) {
    Mail.scope.launch { runCatching { Mail.api.me() } }
  }

  override fun onItem(context: Context, item: CocoItem) {
    val at = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
    val what = "${item.containerName} ${item.title.take(30)}".trim()
    var shown = false
    Mail.settings.lastPush = when {
      item.app != MAIL_APP -> "$at ignored (app=${item.app})"
      !CocoAuth.account.isSignedIn -> "$at ignored, signed out ($what)"
      AppForeground.on -> "$at skipped, app was open ($what)"
      !CocoNotifier.canPost(context) -> "$at NOT SHOWN: notification permission is off ($what)"
      else -> {
        Mail.notifications.show(item)
        shown = true
        "$at shown ($what)"
      }
    }
    // The drawer's unread counts changed.
    if (CocoAuth.account.isSignedIn) Mail.scope.launch { runCatching { Mail.sidebar.refresh() } }
    // An "always translate" rule for this sender or language: the notification is replaced by its translation, without
    // holding up the next message.
    if (shown) PushFollowUp.launch(context) { if (Mail.notifications.translate(item)) Mail.settings.lastPush = "$at shown, then translated ($what)" }
  }

  override fun onSync(context: Context, app: String) {
    if (CocoAuth.account.isSignedIn) Mail.scope.launch { runCatching { Mail.sidebar.refresh() } }
  }
}

/** What mail's notification buttons and Peek do on the mail server (core:push runs everything around it). */
object MailItemActions : ItemActions {
  override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) {
    val ref = MailRef.of(item) ?: error("Not a mail item: ${item.id}")
    val api = Mail.api
    when (action) {
      ItemAction.Reply -> {
        val m = api.message(ref.account, ref.message)
        api.send(replyRequest(ref.account, m, text ?: return))
        runCatching { api.setSeen(ref.account, ref.message, true) }
      }
      ItemAction.MarkRead -> {
        api.setSeen(ref.account, ref.message, true)
        runCatching { Mail.cache.setSeen(item.toMailItem(), true) } // the copy on the phone follows
      }
      ItemAction.Archive -> api.move(ref.account, ref.message, Move.Archive)
      ItemAction.Spam -> api.move(ref.account, ref.message, Move.Spam)
      ItemAction.Delete -> api.move(ref.account, ref.message, Move.Delete)
      else -> return
    }
    runCatching { Mail.sidebar.refresh() }
  }

  override fun openIntent(context: Context, item: CocoItem): Intent {
    val ref = MailRef.of(item)
    val mail = item.toMailItem()
    return openMailIntent(context, ref?.account ?: 0, ref?.message.orEmpty(), mail.from_addr, mail.subject, mail.internal_date)
  }
}

/** The readable text of a message: its text part, else its HTML as text, without a PGP signature wrapper. */
fun plainBody(m: FullMessage): String =
  stripPgpSigned(m.text?.takeIf { it.isNotBlank() } ?: m.html?.let { TextCleanup.htmlToText(it) }.orEmpty())

fun openMailIntent(ctx: Context, account: Int, id: String, from: String?, subject: String?, date: Long): Intent =
  Intent(ctx, MainActivity::class.java).apply {
    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    putExtra(EXTRA_ACCOUNT, account); putExtra(EXTRA_MESSAGE, id)
    putExtra(EXTRA_FROM, from); putExtra(EXTRA_SUBJECT, subject); putExtra(EXTRA_DATE, date)
  }

/** Where a mail can be moved, by the labels it gets and loses, and what is said once it is [done]. */
enum class Move(val done: String, val add: List<String> = emptyList(), val remove: List<String> = emptyList()) {
  Archive("Archived", remove = listOf("INBOX")),
  Delete("Moved to trash", add = listOf("TRASH"), remove = listOf("INBOX")),
  Spam("Marked as spam", add = listOf("SPAM"), remove = listOf("INBOX")),
  Restore("Moved to the inbox", add = listOf("INBOX"), remove = listOf("TRASH")),
  NotSpam("Moved to the inbox", add = listOf("INBOX"), remove = listOf("SPAM")),
  Star("Starred", add = listOf("STARRED")),
  Unstar("Star removed", remove = listOf("STARRED")),
}

suspend fun MailApi.move(account: Int, id: String, to: Move): Undo? = modify(account, id, to.add, to.remove)

/** A plain-text reply to [m], to where its sender wants answers: threaded, and on an own domain from the address the mail came to. */
fun replyRequest(account: Int, m: FullMessage, text: String) = SendRequest(
  account, to = m.reply.to, subject = replySubject(m.subject), text = text, inReplyTo = m.messageId, references = m.references, threadId = m.threadId, from = m.alias?.address,
)

package app.coco.messenger.notify

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.content.Intent
import app.coco.core.ai.PushTranslation
import app.coco.core.ai.replyText
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.items.dataInt
import app.coco.core.items.dataLong
import app.coco.core.items.dataString
import app.coco.core.push.CocoNotifier
import app.coco.core.push.ItemApp
import app.coco.core.push.PushFollowUp
import app.coco.messenger.CocoApp
import app.coco.messenger.MainActivity
import app.coco.messenger.MessengerBrand
import app.coco.messenger.PeekActivity
import app.coco.messenger.R
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.StateRequest
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.conversationId
import app.coco.messenger.data.Contacts
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.sms.SmsSender
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The app of messenger's items (docs/SHARED.md §1). */
const val SMS_APP = "sms"

/**
 * Messenger's part of the shared notifications (core:push): every new SMS or MMS, whether it arrived on this phone or on
 * another one (pushed by the server), is a [CocoItem] and goes through [notify]: one chat-style notification per
 * conversation (tag = the conversation id), with the shared buttons and Peek.
 */
object MessengerItems {
  const val CHANNEL_MESSAGES = "messages"
  const val CHANNEL_SYNC = "sync"

  fun install(context: Context) {
    CocoNotifier.install(
      context,
      ItemApp(
        app = SMS_APP,
        name = MessengerBrand.appName,
        channel = CHANNEL_MESSAGES,
        channelName = context.getString(R.string.channel_messages),
        fallbackTitle = "New message",
        smallIcon = R.drawable.ic_stat_message,
        actions = MessengerItemActions,
        peek = PeekActivity::class.java,
        color = MessengerBrand.notificationColor,
        conversation = true,
        canReply = { canReceive(it.dataString("address") ?: it.who) },
      ),
    )
    CocoNotifier.channel(context, CHANNEL_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN)
  }

  /**
   * A new SMS: notified, its conversation fetched into the cache (so Peek opens instantly), screens refreshed. Its
   * translation, where a rule asks for one, follows without holding up the next message (core:push PushFollowUp).
   */
  fun notify(context: Context, sms: CocoItem) {
    val item = named(context, sms)
    CocoNotifier.show(context, item)
    Cloud.notifyChanged()
    val ref = SmsRef.of(context, item)
    // An "always translate" rule for this contact or language: the notification is replaced by its translation.
    if (Cloud.registered.value) {
      PushFollowUp.launch(context) {
        val translated = PushTranslation.translate(item, Cloud.api(context).translate, Cloud.translation, "sms:${ref.addressKey}", title = false)
        if (translated != null) CocoNotifier.show(context, translated, update = true)
      }
    }
    if (ref.lineId != PHONE && Cloud.registered.value) {
      (context.applicationContext as? CocoApp)?.scope?.launch {
        Cloud.prefetchThread(context, ref.lineId, ref.addressKey)
        runCatching { Cloud.refreshViews(context) }
      }
    }
  }

  /** The conversation (its contact) that is on screen, if any. */
  @Volatile var onScreen: String? = null

  /**
   * A message of the owner's that didn't go out, and [why] if that is known: said in its conversation's notification. While that is
   * on screen the message itself says that it failed.
   */
  fun notSent(context: Context, msg: SmsMessage, why: String? = null) {
    if (onScreen == addressKey(msg.address)) {
      if (why != null) Handler(Looper.getMainLooper()).post { Toast.makeText(context, why, Toast.LENGTH_LONG).show() }
      return
    }
    CocoNotifier.show(context, named(context, fromSms(context, msg)), error = "Your message wasn't sent. ${why ?: "Open the chat to try again."}")
  }

  /** With the contact's name for its number, which stays in `data`. */
  private fun named(context: Context, item: CocoItem): CocoItem {
    val name = Contacts.nameOf(context, SmsRef.of(context, item).address)
    // In a group: who wrote.
    val who = item.dataString("sender")?.let { "${Contacts.nameOf(context, it)} (group)" } ?: name
    return item.copy(who = who, title = name)
  }

  /** An SMS of this phone, as the same item the server pushes for one that arrived on another phone. */
  fun fromSms(context: Context, msg: SmsMessage): CocoItem {
    val config = CloudConfig(context)
    val deviceId = config.deviceId
    val lineId = if (config.isRegistered) SimLines.lineFor(context, msg.subId) ?: PHONE else PHONE
    val key = addressKey(msg.address)
    return CocoItem(
      app = SMS_APP,
      id = "${deviceId ?: LOCAL}:${msg.id}",
      container = if (lineId != PHONE) lineId.toString() else "",
      containerName = Cloud.lines.value.firstOrNull { it.id == lineId }?.name.orEmpty(),
      thread = conversationId(lineId, key),
      date = msg.date,
      title = msg.address,
      who = msg.address,
      snippet = msg.body,
      fromMe = !msg.isIncoming,
      unread = true,
      data = buildJsonObject {
        put("lineId", lineId)
        put("addressKey", key)
        put("address", msg.address)
        msg.sender?.let { put("sender", it) }
        put("localId", msg.id)
        put("subId", msg.subId)
        if (deviceId != null) put("deviceId", deviceId)
      },
    )
  }

  /** In place of the device id in this phone's message ids, without an account. */
  const val LOCAL = "local"
}

/** Where an SMS item lives: its conversation (line + contact), and its row in this phone's SMS database, if any. */
data class SmsRef(
  val lineId: Int,
  val addressKey: String,
  val address: String,
  /** The row in this phone's SMS database: set only for a message that arrived on this phone. */
  val localId: Long?,
  val subId: Int,
) {
  val local: Boolean get() = localId != null

  /** The line to find it on now: a notification from before the account went still names the server's. */
  val line: Int get() = if (Cloud.registered.value || !local) lineId else PHONE

  companion object {
    fun of(context: Context, item: CocoItem): SmsRef = of(item, CloudConfig(context).deviceId)

    /**
     * The thread is the conversation id "<lineId>:<addressKey>" (docs/SHARED.md §1); `data` carries the rest.
     * [ownDeviceId] is this phone's id with the messenger server (null when signed out).
     */
    fun of(item: CocoItem, ownDeviceId: String?): SmsRef {
      val lineId = item.dataInt("lineId") ?: item.thread.substringBefore(':').toIntOrNull() ?: PHONE
      val address = item.dataString("address") ?: item.who
      val key = item.dataString("addressKey") ?: item.thread.substringAfter(':', "").takeIf { it.isNotEmpty() } ?: addressKey(address)
      // The server's items carry the sending phone's local id too: it's ours only if that phone is this one.
      val device = item.dataString("deviceId")
      val localId = item.dataLong("localId")?.takeIf { device == null || device == ownDeviceId }
      return SmsRef(lineId, key, address, localId, item.dataInt("subId") ?: -1)
    }
  }
}

/** What messenger's notification buttons and Peek do: the same as the buttons in the app, whether there is an account or not. */
object MessengerItemActions : ItemActions {
  override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) {
    val r = SmsRef.of(context, item)
    when (action) {
      ItemAction.Reply -> {
        val typed = text ?: return
        // Remembered in the chat ("Remember my choice"): the reply goes out translated as well.
        val body = if (!Cloud.registered.value) typed
        else replyText(typed, Cloud.api(context).translate, Cloud.translation, Cloud.sentTranslations, "sms:${r.addressKey}")
        if (r.local) SmsSender.send(context, r.address, body, subId = r.subId)
        else Cloud.sendLater(context, r.lineId, r.address, body)
        // Replying reads the whole conversation (the server does the same for a send through it).
        Cloud.setState(context, r.line, r.addressKey, StateRequest(read = true))
      }
      ItemAction.MarkRead -> Cloud.setState(context, r.line, r.addressKey, StateRequest(read = true, until = item.date))
      ItemAction.Archive -> Cloud.setState(context, r.line, r.addressKey, StateRequest(archived = true))
      ItemAction.Spam -> Cloud.setSpam(context, r.line, r.addressKey, true)
      ItemAction.Delete -> Cloud.setTrashed(context, r.line, r.addressKey, true)
      else -> Unit
    }
  }

  override fun openIntent(context: Context, item: CocoItem): Intent {
    val r = SmsRef.of(context, item)
    return MainActivity.openConversationIntent(context, r.line, r.addressKey, r.address)
  }
}

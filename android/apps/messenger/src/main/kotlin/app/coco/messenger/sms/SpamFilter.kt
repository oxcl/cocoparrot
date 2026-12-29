package app.coco.messenger.sms

import android.content.Context
import android.util.Log
import app.coco.core.auth.CocoAuth
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.addressKey
import app.coco.core.items.TextFold
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.Contacts
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.cloud.groupOf
import app.coco.messenger.notify.MessengerItems
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps out of the inbox what the person blocked, and spam, on a server whose AI decides (docs/ai/API.md, "Decisions"). Only texts of senders the person has
 * nothing to do with yet are asked about. When nobody answers in time, a text arrives like any other.
 */
object SpamFilter {
  /** Android gives a receiver about ten seconds. */
  private const val PATIENCE_MS = 7_000L

  /** A message of somebody else that was just stored: into Spam without a sound, or its notification. */
  suspend fun arrived(context: Context, id: Long) {
    val message = SmsRepository(context).message(id) ?: return
    if (!isBlocked(context, message) && !isSpam(context, message)) return MessengerItems.notify(context, MessengerItems.fromSms(context, message))
    PhoneState.get(context).hide(listOf(message), spam = true)
    Cloud.notifyChanged()
  }

  private fun isBlocked(context: Context, message: SmsMessage) =
    isBlocked(message, PhoneState.get(context).blocked.value) { Contacts.nameOf(context, message.address) != message.address }

  /** From a blocked number, or with a blocked word in it, unless the person knows who wrote it. */
  internal fun isBlocked(message: SmsMessage, blocked: List<Blocked>, isContact: () -> Boolean): Boolean {
    val key = addressKey(message.address)
    if (blocked.any { !it.word && it.key == key }) return true
    val words = blocked.filter { it.word }.ifEmpty { return false }
    val text = TextFold.normalize(message.body)
    return words.any { it.key in text } && !isContact()
  }

  private suspend fun isSpam(context: Context, message: SmsMessage): Boolean = try {
    val config = CloudConfig(context)
    config.isRegistered && config.spamFilter && CocoAuth.account.isSignedIn && isStranger(context, message) &&
      withTimeoutOrNull(PATIENCE_MS) { Cloud.api(context).isSpam(message.address, message.body) } == true
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w("SpamFilter", "Couldn't ask", e)
    false
  }

  private fun isStranger(context: Context, message: SmsMessage): Boolean {
    val key = addressKey(message.address)
    return isStranger(
      message, isContact = Contacts.nameOf(context, message.address) != message.address,
      isTrusted = PhoneState.get(context).trusts(key), chat = SmsRepository(context).messagesForKey(key),
    )
  }

  /** A group is started by people one knows, and who was answered or was once taken out of Spam is no stranger. */
  internal fun isStranger(message: SmsMessage, isContact: Boolean, isTrusted: Boolean, chat: List<SmsMessage>): Boolean =
    message.body.isNotBlank() && groupOf(message.address) == null && !isContact && !isTrusted && chat.none { it.type != RECEIVED }

  private const val RECEIVED = 1
}

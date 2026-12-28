package app.coco.messenger.sms

import android.content.Context
import android.util.Log
import app.coco.core.auth.CocoAuth
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.data.Contacts
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.cloud.groupOf
import app.coco.messenger.notify.MessengerItems
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps spam out of the inbox, on a server whose AI decides (docs/ai/API.md, "Decisions"). Only texts of senders the person has
 * nothing to do with yet are asked about. When nobody answers in time, a text arrives like any other.
 */
object SpamFilter {
  /** Android gives a receiver about ten seconds. */
  private const val PATIENCE_MS = 7_000L

  /** A message of somebody else that was just stored: into Spam without a sound, or its notification. */
  suspend fun arrived(context: Context, id: Long) {
    val message = SmsRepository(context).message(id) ?: return
    if (!isSpam(context, message)) return MessengerItems.notify(context, MessengerItems.fromSms(context, message))
    PhoneState.get(context).hide(listOf(message), spam = true)
    Cloud.notifyChanged()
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

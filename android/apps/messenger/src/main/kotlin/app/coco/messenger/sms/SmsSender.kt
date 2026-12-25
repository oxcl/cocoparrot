package app.coco.messenger.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.SmsRepository

object SmsSender {
  const val EXTRA_MESSAGE_ID = "messageId"
  const val EXTRA_PART = "part"
  const val EXTRA_OUTBOX_ID = "outboxId"

  /**
   * Writes the message to the SMS database as "outbox", hands it to the radio, and lets
   * [SmsSentReceiver] flip it to sent/failed. [outboxId] is set for messages queued elsewhere (web, another phone, an
   * agent). [subId] picks the SIM (-1 = the default one).
   * Returns the SMS row id.
   */
  fun send(context: Context, address: String, body: String, outboxId: String? = null, subId: Int = -1): Long {
    val repo = SmsRepository(context)
    val id = repo.insertOutgoing(address, body, subId)
    fun sentIntent(part: Int) = PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, SmsSentReceiver::class.java)
        .setData(Uri.parse("coco-sms:$id/$part")) // tells the parts' intents apart
        .putExtra(EXTRA_MESSAGE_ID, id)
        .putExtra(EXTRA_PART, part)
        .putExtra(EXTRA_OUTBOX_ID, outboxId),
      // Mutable: the telephony stack adds error details to this explicit intent.
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    try {
      val sms = SimLines.smsManager(context, subId)
      val parts = sms.divideMessage(body)
      PartsLeft(context).start(id, maxOf(parts.size, 1))
      if (parts.size > 1) sms.sendMultipartTextMessage(address, null, parts, ArrayList(parts.indices.map(::sentIntent)), null)
      else sms.sendTextMessage(address, null, body, sentIntent(0), null)
    } catch (e: Exception) {
      repo.setType(id, android.provider.Telephony.Sms.MESSAGE_TYPE_FAILED)
      outboxId?.let { CloudSync.reportOutbox(context, it, sent = false, error = e.message) }
      CloudSync.upsert(context, listOf(id))
      throw e
    }
    CloudSync.syncNow(context)
    return id
  }
}

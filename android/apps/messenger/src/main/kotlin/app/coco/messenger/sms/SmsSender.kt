package app.coco.messenger.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.SmsRepository

object SmsSender {
  const val EXTRA_MESSAGE_ID = "messageId"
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
    val sentIntent = PendingIntent.getBroadcast(
      context,
      id.toInt(),
      Intent(context, SmsSentReceiver::class.java)
        .putExtra(EXTRA_MESSAGE_ID, id)
        .putExtra(EXTRA_OUTBOX_ID, outboxId),
      // Mutable: the telephony stack adds error details to this explicit intent.
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    try {
      val sms = SimLines.smsManager(context, subId)
      val parts = sms.divideMessage(body)
      if (parts.size > 1) {
        // Only the last part reports back, so the message is marked sent once all parts are out.
        val intents = ArrayList<PendingIntent?>(parts.map { null })
        intents[intents.lastIndex] = sentIntent
        sms.sendMultipartTextMessage(address, null, parts, intents, null)
      } else {
        sms.sendTextMessage(address, null, body, sentIntent, null)
      }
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

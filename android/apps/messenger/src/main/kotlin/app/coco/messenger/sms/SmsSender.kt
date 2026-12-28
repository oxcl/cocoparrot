package app.coco.messenger.sms

import android.app.PendingIntent
import android.content.BroadcastReceiver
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
   * [SmsSentReceiver] flip it to sent/failed and [SmsDeliveredReceiver] note that it arrived. [outboxId] is set for messages queued elsewhere (web, another phone, an
   * agent). [subId] picks the SIM (-1 = the default one).
   * Returns the SMS row id.
   */
  fun send(context: Context, address: String, body: String, outboxId: String? = null, subId: Int = -1): Long {
    val repo = SmsRepository(context)
    val id = repo.insertOutgoing(address, body, subId)
    fun answer(part: Int, receiver: Class<out BroadcastReceiver>) = PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, receiver)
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
      PartsLeft(context, PartsLeft.DELIVERED).start(id, maxOf(parts.size, 1))
      if (parts.size > 1) sms.sendMultipartTextMessage(address, null, parts, ArrayList(parts.indices.map { answer(it, SmsSentReceiver::class.java) }), ArrayList(parts.indices.map { answer(it, SmsDeliveredReceiver::class.java) }))
      else sms.sendTextMessage(address, null, body, answer(0, SmsSentReceiver::class.java), answer(0, SmsDeliveredReceiver::class.java))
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

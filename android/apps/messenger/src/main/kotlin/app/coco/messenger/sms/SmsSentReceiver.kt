package app.coco.messenger.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony.Sms
import android.telephony.SmsMessage
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.MessengerItems

/** The radio's answer for an outgoing SMS, or for one part of a long one ([PartsLeft]). */
class SmsSentReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getLongExtra(SmsSender.EXTRA_MESSAGE_ID, -1)
    if (id < 0) return
    val ok = PartsLeft(context).answered(id, intent.getIntExtra(SmsSender.EXTRA_PART, 0), resultCode == Activity.RESULT_OK) ?: return
    val repo = SmsRepository(context)
    repo.setType(id, if (ok) Sms.MESSAGE_TYPE_SENT else Sms.MESSAGE_TYPE_FAILED)
    Cloud.notifyChanged()
    CloudSync.upsert(context, listOf(id))
    val outboxId = intent.getStringExtra(SmsSender.EXTRA_OUTBOX_ID)
    if (outboxId != null) CloudSync.reportOutbox(context, outboxId, sent = ok, error = if (ok) null else "Radio error code $resultCode")
    else if (!ok) repo.message(id)?.let { MessengerItems.notSent(context, it) }
  }
}

/** The network's word that an SMS, or one part of a long one, is on the other phone. Not every network says it. */
class SmsDeliveredReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getLongExtra(SmsSender.EXTRA_MESSAGE_ID, -1)
    val pdu = intent.getByteArrayExtra("pdu") ?: return
    if (id < 0) return
    val status = runCatching { SmsMessage.createFromPdu(pdu, intent.getStringExtra("format") ?: SmsMessage.FORMAT_3GPP) }.getOrNull()?.status ?: return
    // 3GPP TS 23.040, 9.2.3.15: up to 0x1F it arrived, up to 0x3F the network still tries.
    if (status in 0x20..0x3F) return
    val ok = PartsLeft(context, PartsLeft.DELIVERED).answered(id, intent.getIntExtra(SmsSender.EXTRA_PART, 0), status < 0x20) ?: return
    SmsRepository(context).setDelivery(id, if (ok) Sms.STATUS_COMPLETE else Sms.STATUS_FAILED)
    Cloud.notifyChanged()
  }
}

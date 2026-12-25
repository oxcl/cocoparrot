package app.coco.messenger.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony.Sms
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.data.SmsRepository

/** Result of an outgoing SMS from the radio. */
class SmsSentReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getLongExtra(SmsSender.EXTRA_MESSAGE_ID, -1)
    if (id < 0) return
    val ok = resultCode == Activity.RESULT_OK
    SmsRepository(context).setType(id, if (ok) Sms.MESSAGE_TYPE_SENT else Sms.MESSAGE_TYPE_FAILED)
    CloudSync.upsert(context, listOf(id))
    intent.getStringExtra(SmsSender.EXTRA_OUTBOX_ID)?.let { outboxId ->
      CloudSync.reportOutbox(context, outboxId, sent = ok, error = if (ok) null else "Radio error code $resultCode")
    }
  }
}

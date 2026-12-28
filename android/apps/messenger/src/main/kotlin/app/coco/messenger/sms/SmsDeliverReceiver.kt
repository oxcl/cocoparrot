package app.coco.messenger.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.mms.inBackground

/** Incoming SMS: save it, notify (as a CocoItem, like one pushed from another phone) unless it is spam, and push it to the cloud. */
class SmsDeliverReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
    val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
    if (parts.isEmpty()) return
    val subId = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
    val repo = SmsRepository(context)
    val stored = ArrayList<Long>()
    // A long SMS arrives as several parts in one broadcast; join them per sender.
    parts.groupBy { it.displayOriginatingAddress ?: "" }.forEach { (address, msgs) ->
      val body = msgs.joinToString("") { it.displayMessageBody ?: "" }
      try {
        stored += repo.insertIncoming(address, body, msgs.first().timestampMillis, subId)
      } catch (e: Exception) {
        Log.e("SmsDeliverReceiver", "Couldn't store incoming SMS", e)
      }
    }
    inBackground(context) {
      stored.forEach { SpamFilter.arrived(context, it) }
      CloudSync.syncNow(context) // now it is known what is spam
    }
  }
}

package app.coco.messenger.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Required for the default-SMS role. MMS download isn't implemented yet. */
class MmsDeliverReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) = Unit
}

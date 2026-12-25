package app.coco.core.push

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * The words of UnifiedPush (specification AND_3), an open standard: one app on the phone, the distributor, receives for all
 * the others. Coco Push is a distributor; core:push-unified is the side of the app that is received for.
 */
object UnifiedPush {
  private const val TO_DISTRIBUTOR = "org.unifiedpush.android.distributor."
  private const val TO_APP = "org.unifiedpush.android.connector."

  const val REGISTER = TO_DISTRIBUTOR + "REGISTER"
  const val UNREGISTER = TO_DISTRIBUTOR + "UNREGISTER"
  const val MESSAGE_ACK = TO_DISTRIBUTOR + "MESSAGE_ACK"

  const val NEW_ENDPOINT = TO_APP + "NEW_ENDPOINT"
  const val REGISTRATION_FAILED = TO_APP + "REGISTRATION_FAILED"
  const val MESSAGE = TO_APP + "MESSAGE"
  const val UNREGISTERED = TO_APP + "UNREGISTERED"
  const val RAISE_TO_FOREGROUND = TO_APP + "RAISE_TO_FOREGROUND"

  const val TOKEN = "token"
  const val ENDPOINT = "endpoint"
  const val BYTES = "bytesMessage"
  const val ID = "id"
  const val REASON = "reason"
  /** What the registration is for, shown by the distributor. */
  const val PURPOSE = "message"
  private const val WHO = "pi"

  const val INTERNAL_ERROR = "INTERNAL_ERROR"
  const val NETWORK = "NETWORK"
  const val ACTION_REQUIRED = "ACTION_REQUIRED"
  const val VAPID_REQUIRED = "VAPID_REQUIRED"

  /** Sends to a distributor, which has to know who asks: by Android itself since version 14, by a pending intent before. */
  fun ask(context: Context, distributor: String, action: String, extras: Intent.() -> Unit) {
    val intent = Intent(action).setPackage(distributor).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).apply(extras)
    if (Build.VERSION.SDK_INT >= 34) {
      context.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
    } else {
      context.sendBroadcast(intent.putExtra(WHO, identity(context)))
    }
  }

  /** The app that sent [intent] to [receiver]; null when it doesn't say. */
  fun sender(receiver: BroadcastReceiver, intent: Intent): String? {
    if (Build.VERSION.SDK_INT >= 34) receiver.sentFromPackage?.let { return it }
    @Suppress("DEPRECATION")
    return intent.getParcelableExtra<PendingIntent>(WHO)?.creatorPackage
  }

  /** For the result of a distributor's `unifiedpush://link` page. */
  fun identify(context: Context, result: Intent): Intent = result.putExtra(WHO, identity(context))

  /** Leads nowhere; it only shows whose it is. */
  private fun identity(context: Context) =
    PendingIntent.getBroadcast(context, 0, Intent().setPackage("org.unifiedpush.dummy_app"), PendingIntent.FLAG_IMMUTABLE)

  fun distributors(context: Context): List<String> =
    context.packageManager.queryBroadcastReceivers(Intent(REGISTER), 0).map { it.activityInfo.packageName }.distinct()
}

package app.coco.messenger.sms

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.telephony.TelephonyManager

/** Handles "respond via message" (quick replies when declining a call). */
class HeadlessSmsSendService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
      val address = intent.data?.let(::addressFromUri)
      val body = intent.getStringExtra(Intent.EXTRA_TEXT)
      if (!address.isNullOrBlank() && !body.isNullOrBlank()) {
        runCatching { SmsSender.send(this, address, body) }
      }
    }
    stopSelf(startId)
    return START_NOT_STICKY
  }

  companion object {
    fun addressFromUri(uri: Uri): String? =
      uri.schemeSpecificPart?.substringBefore('?')?.split(',', ';')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
  }
}

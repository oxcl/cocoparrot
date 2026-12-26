package app.coco.dialer.call

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

fun isPhoneApp(context: Context): Boolean = context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)

/** Android's question whether this app becomes the phone app. */
fun phoneAppRequest(context: Context): Intent = context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_DIALER)

/** A call for help is never kept waiting by a question. */
fun isEmergency(context: Context, number: String): Boolean = runCatching { context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false)

/** Calls [number], through the phone's own dialer while this app isn't allowed to. Without a SIM that's chosen for calls the call screen asks. */
fun dial(context: Context, number: String) = place(context, telUri(number))

fun dialVoicemail(context: Context) = place(context, Uri.fromParts("voicemail", "", null))

private fun place(context: Context, uri: Uri) {
  if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) context.getSystemService(TelecomManager::class.java).placeCall(uri, null)
  else try {
    context.startActivity(Intent(Intent.ACTION_DIAL, uri).setPackage(context.getSystemService(TelecomManager::class.java).systemDialerPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  } catch (_: ActivityNotFoundException) {
    // A tablet without a phone app.
  }
}

private val SECRET = Regex("""\*#\*#(\d+)#\*#\*""")

/** *#*#4636#*#* and the like open hidden pages of the phone. True when [typed] is one, which was sent. */
fun sendSecretCode(context: Context, typed: String): Boolean {
  val code = SECRET.matchEntire(typed)?.groupValues?.get(1) ?: return false
  return runCatching { context.getSystemService(TelephonyManager::class.java).sendDialerSpecialCode(code) }.isSuccess
}

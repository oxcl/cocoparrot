package app.coco.messenger.cloud

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.Json

/** This phone's SIMs, and how they map to the server's line ids. */
object SimLines {
  private val json = Json { ignoreUnknownKeys = true }

  /** Active SIMs. Empty when the phone permission isn't granted (the server then keeps one "SMS" line for this phone). */
  fun discover(context: Context): List<SimLine> {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return emptyList()
    }
    return try {
      val sm = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
      sm.activeSubscriptionInfoList.orEmpty().map { info ->
        val number = runCatching {
          if (Build.VERSION.SDK_INT >= 33) sm.getPhoneNumber(info.subscriptionId) else @Suppress("DEPRECATION") info.number
        }.getOrNull()?.takeIf { it.isNotBlank() }
        SimLine(
          subId = info.subscriptionId,
          slot = info.simSlotIndex,
          number = number,
          carrier = (info.displayName ?: info.carrierName)?.toString()?.takeIf { it.isNotBlank() },
        )
      }
    } catch (e: SecurityException) {
      Log.w("SimLines", "Can't read SIMs", e)
      emptyList()
    }
  }

  /** How many SIM cards the phone has room for, which it says without a permission. */
  fun slots(context: Context): Int = context.getSystemService(TelephonyManager::class.java)?.let { if (Build.VERSION.SDK_INT >= 30) it.activeModemCount else @Suppress("DEPRECATION") it.phoneCount } ?: 0

  /** The keys of this phone's own numbers, as far as its SIMs say them: in a group's message the owner is one of the people. */
  fun ownNumbers(context: Context): Set<String> = discover(context).mapNotNull { it.number?.let(::addressKey) }.toSet()

  @Volatile private var cached: Pair<String?, List<OwnLine>>? = null

  fun own(context: Context): List<OwnLine> {
    val raw = CloudConfig(context).ownLinesJson
    cached?.let { (json, lines) -> if (json == raw) return lines }
    val lines = raw?.let { runCatching { json.decodeFromString<List<OwnLine>>(it) }.getOrNull() }.orEmpty()
    cached = raw to lines
    return lines
  }

  fun saveOwn(context: Context, lines: List<OwnLine>) {
    val config = CloudConfig(context)
    config.ownLinesJson = json.encodeToString(lines)
    config.linesRegisteredAt = System.currentTimeMillis()
  }

  /** The server knows this phone's SIMs individually (the phone permission was granted). */
  fun knowsSims(context: Context): Boolean = own(context).any { it.subId >= 0 }

  /** The SIM id to upload with a message: null when the server only has one "SMS" line for this phone. */
  fun uploadSubId(context: Context, subId: Int): Int? = if (knowsSims(context) && subId >= 0) subId else null

  /** The SIM to send from for a line on this phone, or null if the line is on another phone. */
  fun subIdFor(context: Context, lineId: Int): Int? = own(context).firstOrNull { it.id == lineId }?.subId

  /**
   * The server line a local message belongs to, by the same rules as the server (workers/messenger/src/device.ts lineResolver):
   * with SIMs known, the SIM's own line, or for "no SIM" (-1) the first line; a SIM the server doesn't know yet gives
   * null (it will get its own line). With no SIMs known, everything is on the phone's single line.
   */
  fun lineFor(context: Context, subId: Int?): Int? {
    val lines = own(context)
    if (!lines.any { it.subId >= 0 }) return lines.firstOrNull()?.id
    if (subId == null || subId < 0) return lines.firstOrNull()?.id
    return lines.firstOrNull { it.subId == subId }?.id
  }

  fun smsManager(context: Context, subId: Int?): SmsManager {
    val one = subId != null && subId >= 0
    if (Build.VERSION.SDK_INT >= 31) return context.getSystemService(SmsManager::class.java).let { if (one) it.createForSubscriptionId(subId) else it }
    // Before Android 12 it is no system service.
    @Suppress("DEPRECATION")
    return if (one) SmsManager.getSmsManagerForSubscriptionId(subId) else SmsManager.getDefault()
  }
}

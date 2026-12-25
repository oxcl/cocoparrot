@file:Suppress("DEPRECATION") // CallAudioState: its successor needs Android 14.

package app.coco.dialer.call

import android.app.NotificationManager
import android.content.Intent
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import app.coco.dialer.DialerApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * What the phone starts for a call when this is its default phone app. The phone itself rings; this shows the call. It needs
 * neither the network nor an account, and nothing in it waits for the contacts.
 */
class CallService : InCallService() {
  private val notifications by lazy { CallNotifications(this) }
  private var shown: Job? = null
  private val nearEar: PowerManager.WakeLock? by lazy {
    val power = getSystemService(PowerManager::class.java)
    if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "coco-dialer:call") else null
  }

  override fun onCreate() {
    super.onCreate()
    Calls.service = this
    val app = DialerApp.of(this)
    // The name may come after the call: the notification follows both.
    shown = app.scope.launch { combine(Calls.all, app.data.people) { calls, people -> calls to people }.collect { (calls, people) -> notifications.show(calls, people) } }
  }

  override fun onCallAdded(call: Call) {
    val rings = call.state == Call.STATE_RINGING
    Calls.added(call)
    // One that comes in is announced by its notification, which opens the screen over a locked phone.
    if (!rings) startActivity(CallActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }

  override fun onCallRemoved(call: Call) = Calls.removed(call)

  @Deprecated("Deprecated in Java")
  override fun onCallAudioStateChanged(audioState: CallAudioState?) {
    Calls.soundChanged(audioState)
    changed()
  }

  override fun onBringToForeground(showDialpad: Boolean) = startActivity(CallActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

  /** Dark at the ear: only while talking with the phone held to it. */
  fun changed() {
    val lock = nearEar ?: return
    val atEar = Calls.sound.value.route == CallAudioState.ROUTE_EARPIECE && Calls.all.value.any { it.phase == Phase.Active || it.phase == Phase.Dialing }
    if (atEar && !lock.isHeld) lock.acquire(6 * 60 * 60 * 1000L) else if (!atEar && lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
  }

  fun sims(): List<Sim> = try {
    val telecom = getSystemService(TelecomManager::class.java)
    telecom.callCapablePhoneAccounts.map { Sim(it, telecom.getPhoneAccount(it)?.label?.toString().orEmpty().ifEmpty { "SIM" }) }
  } catch (_: SecurityException) {
    emptyList()
  }

  /** The SIM of a call, when there is more than one. */
  fun simName(handle: PhoneAccountHandle): String? = sims().takeIf { it.size > 1 }?.firstOrNull { it.handle == handle }?.name

  override fun onDestroy() {
    Calls.over()
    shown?.cancel()
    getSystemService(NotificationManager::class.java).run { CallNotifications.IDS.forEach(::cancel) }
    if (nearEar?.isHeld == true) nearEar?.release()
    Calls.service = null
    super.onDestroy()
  }
}

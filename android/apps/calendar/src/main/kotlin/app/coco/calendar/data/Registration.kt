package app.coco.calendar.data

import android.os.Build
import app.coco.core.common.KeyValueStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.TimeZone

/**
 * Tells the server about this phone: its push token (the server nudges it to sync with a silent push), its time zone,
 * the session it is signed in with and when its next alarm is due. [register] is done at sign-in, at every start, when
 * Firebase issues a new token and once in a while in the background, so the session never idles out and the server's copy
 * of the token stays right. One thing at a time, so a sign-out is not undone by a registration beside it.
 */
class Registration(
  private val api: () -> CalendarApi,
  private val kv: KeyValueStore,
  private val installationId: () -> String,
  private val pushToken: suspend () -> String?,
  private val signedIn: () -> Boolean,
) {
  private val lock = Mutex()

  suspend fun register() = lock.withLock {
    if (!signedIn()) return@withLock
    val res = api().registerDevice(DeviceRequest(installationId(), Build.MODEL ?: "Android phone", pushToken(), TimeZone.getDefault().id))
    kv.putString(KEY_DEVICE, res.deviceId)
  }

  /** The next alarm is at [at] now. True when the server has yet to hear it ([sendWake]). */
  fun wakeChanged(at: Long?): Boolean {
    kv.putString(KEY_WAKE, at.toString())
    return signedIn() && kv.getString(KEY_WAKE_SENT) != at.toString()
  }

  /** Tells the server when the next alarm is due, if it doesn't know yet. */
  suspend fun sendWake() = lock.withLock {
    val at = kv.getString(KEY_WAKE) ?: return@withLock
    if (!signedIn() || kv.getString(KEY_DEVICE) == null || kv.getString(KEY_WAKE_SENT) == at) return@withLock
    api().setWake(at.toLongOrNull())
    kv.putString(KEY_WAKE_SENT, at)
  }

  /** Signing out on purpose: the server stops nudging this phone, then [signOut]. */
  suspend fun signOut(signOut: suspend () -> Unit) = lock.withLock {
    kv.getString(KEY_DEVICE)?.let { id -> runCatching { withTimeout(5_000) { api().removeDevice(id) } } }
    forget()
    signOut()
  }

  /** The account is gone from this phone. */
  fun forget() {
    kv.remove(KEY_DEVICE)
    kv.remove(KEY_WAKE_SENT)
  }

  private companion object {
    /** The server's id of this phone, kept to remove it again when signing out. */
    const val KEY_DEVICE = "deviceId"

    /** When the next alarm is due ("null": none is coming), and what the server was told last. */
    const val KEY_WAKE = "wakeAt"
    const val KEY_WAKE_SENT = "wakeSent"
  }
}

package app.coco.calendar.data

import android.content.Context
import android.os.Build
import app.coco.core.common.KeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistrar
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.TimeZone

/**
 * Tells the server about this phone: how to reach it (docs/SHARED.md §5), its time zone, the session it is signed
 * in with and when its next alarm is due. [register] does that at sign-in, at every start and once in a while in the background, so the session never
 * idles out and the server's copy stays right; [sendPush] when only the way to reach the phone changed. One thing at a
 * time, so the server ends up with the newest choice and a sign-out is not undone by a registration beside it.
 */
class Registration(
  private val context: Context,
  private val api: () -> CalendarApi,
  private val kv: KeyValueStore,
  private val installationId: () -> String,
  private val signedIn: () -> Boolean,
) {
  private val lock = Mutex()

  suspend fun register() = lock.withLock { if (signedIn()) send() }

  suspend fun sendPush() = lock.withLock {
    if (!signedIn()) return@withLock
    if (kv.getString(KEY_DEVICE) == null) return@withLock send()
    try {
      CocoPush.sync(context, force = true) { api().setPush(it) }
    } catch (e: ApiException) {
      // The server no longer knows this phone.
      if (e.status != 403) throw e
      send()
    }
  }

  private suspend fun send() {
    var push = CocoPush.registration()
    val request = DeviceRequest(installationId(), Build.MODEL ?: "Android phone", TimeZone.getDefault().id, push)
    val res = try {
      api().registerDevice(request)
    } catch (e: ApiException) {
      // The server can't deliver the chosen way: it takes the phone without one, and says what it can.
      if (PushRegistrar.unsupported(e) == null) throw e
      push = null
      api().registerDevice(request.copy(push = null))
    }
    kv.putString(KEY_DEVICE, res.deviceId)
    CocoPush.registered(context, push, res.pushTransports)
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

  /** Signing out on purpose: the server stops sending to this phone, then [signOut]. */
  suspend fun signOut(signOut: suspend () -> Unit) = lock.withLock {
    kv.getString(KEY_DEVICE)?.let { id -> runCatching { withTimeout(5_000) { api().removeDevice(id) } } }
    forget()
    signOut()
  }

  /** The account is gone from this phone. */
  fun forget() {
    kv.remove(KEY_DEVICE)
    kv.remove(KEY_WAKE_SENT)
    CocoPush.signedOut(context)
  }

  private companion object {
    /** The server's id of this phone, kept to remove it again when signing out. */
    const val KEY_DEVICE = "deviceId"

    /** When the next alarm is due ("null": none is coming), and what the server was told last. */
    const val KEY_WAKE = "wakeAt"
    const val KEY_WAKE_SENT = "wakeSent"
  }
}

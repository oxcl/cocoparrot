package app.coco.cloud.data

import android.content.Context
import app.coco.core.common.KeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistrar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tells the server that this phone is here and how to reach it, at every start, once a day and when that changes; 
 * brings the apps' addresses in line, and says when the next alarm is due. One thing at a time, so that a sign-out isn't undone by a registration beside it.
 */
class Registration(
  private val context: Context,
  private val api: () -> PushApi,
  private val apps: ReceivedApps,
  private val kv: KeyValueStore,
  private val installationId: () -> String,
  private val signedIn: () -> Boolean,
) {
  private val lock = Mutex()
  private val _firebaseProject = MutableStateFlow<String?>(null)

  /** The Firebase project whose key the server has. */
  val firebaseProject: StateFlow<String?> = _firebaseProject.asStateFlow()

  suspend fun register(): Unit = lock.withLock {
    if (!signedIn()) return
    var push = CocoPush.registration()
    val res = try {
      api().register(PhoneRequest(installationId(), push))
    } catch (e: ApiException) {
      // The server can't deliver the chosen way: it takes the phone without one, and says what it can.
      if (PushRegistrar.unsupported(e) == null) throw e
      push = null
      api().register(PhoneRequest(installationId()))
    }
    _firebaseProject.value = res.firebaseProject
    CocoPush.registered(context, push, res.pushTransports)
    apps.reconcile(res.addresses)
    // Told anew each time: with another way to be reached the server may have forgotten it.
    kv.remove(KEY_WAKE_SENT)
    tellWake()
  }

  /** The next alarm is at [at] now. True when the server has yet to hear it ([sendWake]). */
  fun wakeChanged(at: Long?): Boolean {
    kv.putString(KEY_WAKE, at.toString())
    return signedIn() && kv.getString(KEY_WAKE_SENT) != at.toString()
  }

  suspend fun sendWake() = lock.withLock { tellWake() }

  /** Tells the server when the next alarm is due, if it doesn't know yet. */
  private suspend fun tellWake() {
    val at = kv.getString(KEY_WAKE) ?: return
    if (!signedIn() || kv.getString(KEY_WAKE_SENT) == at) return
    api().setWake(at.toLongOrNull())
    kv.putString(KEY_WAKE_SENT, at)
  }

  suspend fun signOut(signOut: suspend () -> Unit) = lock.withLock {
    withTimeoutOrNull(5_000) { runCatching { api().removePhone() } }
    signOut()
    signedOut()
  }

  /** The account is gone from this phone. */
  suspend fun signedOut() {
    kv.remove(KEY_WAKE_SENT)
    CocoPush.signedOut(context)
    _firebaseProject.value = null
    apps.signedOut()
  }

  private companion object {
    /** When the next alarm is due ("null": none is coming), and what the server was told last. */
    const val KEY_WAKE = "at"
    const val KEY_WAKE_SENT = "sent"
  }
}

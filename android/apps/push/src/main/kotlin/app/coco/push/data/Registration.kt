package app.coco.push.data

import android.content.Context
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
 * Tells the server that this phone is here and how to reach it, at every start, once a day and when that changes; and
 * brings the apps' addresses in line. One thing at a time, so that a sign-out isn't undone by a registration beside it.
 */
class Registration(
  private val context: Context,
  private val api: () -> PushApi,
  private val apps: ReceivedApps,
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
  }

  suspend fun signOut(signOut: suspend () -> Unit) = lock.withLock {
    withTimeoutOrNull(5_000) { runCatching { api().removePhone() } }
    signOut()
    signedOut()
  }

  /** The account is gone from this phone. */
  suspend fun signedOut() {
    CocoPush.signedOut(context)
    _firebaseProject.value = null
    apps.signedOut()
  }
}

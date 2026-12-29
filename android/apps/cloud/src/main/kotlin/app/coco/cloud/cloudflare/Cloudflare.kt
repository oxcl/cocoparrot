package app.coco.cloud.cloudflare

import android.util.Log
import app.coco.core.auth.SealedStore
import app.coco.cloud.server.CloudflareAccess
import app.coco.cloud.server.CloudflareAccount
import app.coco.cloud.server.NotSignedInException
import app.coco.cloud.server.SetupException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudflareState(
  /** The account the server of all Coco apps on this phone is on; null while nobody is signed in. */
  val account: CloudflareAccount? = null,
  /** The person let Coco in to several accounts: which one? */
  val choices: List<CloudflareAccount> = emptyList(),
  /** At Cloudflare's page in the browser, or just back from it. */
  val signingIn: Boolean = false,
  val error: String? = null,
  /** Cloudflare ended it, not the person. */
  val ended: Boolean = false,
  /** The app that asks right now. */
  val asking: String? = null,
)

/** The one sign-in at Cloudflare for all Coco apps on this phone (docs/coco/PLAN.md), and the app that waits for it. */
class Cloudflare internal constructor(
  private val login: CloudLogin,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val accounts: suspend () -> List<CloudflareAccount>,
  /** Sets up the server, or signs in to the one there is. Whether that worked. */
  private val setUp: suspend () -> Boolean,
) : CloudflareAccess {
  private val _state = MutableStateFlow(
    CloudflareState(account = store.read(ACCOUNT, CloudflareAccount.serializer()).takeIf { login.isIn }),
  )
  val state: StateFlow<CloudflareState> = _state.asStateFlow()

  override val account get() = _state.value.account

  /** An app that can go on, to be brought to the front again. */
  val goesOn: SharedFlow<String> get() = _goesOn
  private val _goesOn = MutableSharedFlow<String>(extraBufferCapacity = 1)

  private var work: Job? = null

  fun signIn(browser: CloudBrowser) {
    if (_state.value.signingIn) return
    _state.update { it.copy(signingIn = true, error = null, choices = emptyList()) }
    work = scope.launch {
      try {
        login.signIn(browser)
        val all = accounts()
        when {
          all.isEmpty() -> throw SetupException("Cloudflare didn't give Coco Cloud an account to work with. Sign in again and choose one.")
          all.size == 1 -> use(all.single())
          else -> _state.update { it.copy(choices = all) }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Not signed in", e)
        login.signOut()
        _state.update { it.copy(error = if (e is IOException) "No connection. Try again." else e.message ?: e.toString()) }
      }
    }.also { job -> job.invokeOnCompletion { _state.update { it.copy(signingIn = false) } } }
  }

  /** The person came back without signing in. */
  fun stopWaiting() {
    work?.cancel()
  }

  fun use(account: CloudflareAccount) {
    store.write(ACCOUNT, account, CloudflareAccount.serializer())
    _state.update { it.copy(account = account, choices = emptyList(), ended = false, error = null) }
    goOn()
  }

  /** The server first, and then the app that asked for it. */
  fun goOn() {
    scope.launch {
      if (setUp()) letGoOn()
    }
  }

  /** There is a server by now, set up here or signed in to by its address. */
  suspend fun letGoOn() {
    val app = _state.value.asking ?: return
    _state.update { it.copy(asking = null) }
    _goesOn.emit(app)
  }

  /** The server and everything on it stay, and so does who is signed in there. */
  suspend fun signOut() {
    store.write(ACCOUNT, null, CloudflareAccount.serializer())
    _state.value = CloudflareState()
    login.signOut()
  }

  override suspend fun token(): String = login.token() ?: throw NotSignedInException().also {
    if (_state.value.account != null) {
      store.write(ACCOUNT, null, CloudflareAccount.serializer())
      _state.update { it.copy(account = null, ended = true) }
    }
  }

  /** The person turns on Coco Cloud in the app [caller], and there is no server for it yet: they are asked to, once Coco Cloud is opened. */
  fun ask(caller: String) {
    _state.update { it.copy(asking = caller, error = null) }
    if (account != null) goOn()
  }

  fun notNow() = _state.update { it.copy(asking = null) }

  private companion object {
    const val ACCOUNT = "account"
  }
}

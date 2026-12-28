package app.coco.cloud.cloudflare

import android.util.Log
import app.coco.core.auth.SealedStore
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CloudState
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CloudflareAccount
import app.coco.core.cloud.CloudflareApi
import app.coco.core.cloud.NotLetInException
import app.coco.core.cloud.SetupException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

data class CloudflareState(
  /** The account all Coco apps on this phone work on; null while nobody is signed in. */
  val account: CloudflareAccount? = null,
  /** The person let Coco in to several accounts: which one? */
  val choices: List<CloudflareAccount> = emptyList(),
  /** At Cloudflare's page in the browser, or just back from it. */
  val signingIn: Boolean = false,
  val error: String? = null,
  /** Cloudflare ended it, not the person. */
  val ended: Boolean = false,
  /** The package names of the apps that use it. Ours get in by themselves, as long as the person doesn't take it back. */
  val apps: Set<String> = emptySet(),
  /** The app that asks right now. */
  val asking: String? = null,
  /** Just signed in, and nobody has chosen yet what answers the apps' AI features. */
  val asksAi: Boolean = false,
)

/** Coco's own server, for notifications: a [CloudSync] as in every app. */
interface OwnServer {
  val state: StateFlow<CloudState>
  fun connect(to: CloudAccess)
}

/**
 * The one sign-in at Cloudflare for all Coco apps on this phone, and which of them may use it (docs/coco/PLAN.md). Coco's own
 * server ([own]) is set up along with the sign-in.
 */
class Cloudflare internal constructor(
  private val login: CloudLogin,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val accounts: suspend () -> List<CloudflareAccount>,
  private val own: OwnServer,
) {
  private val _state = MutableStateFlow(
    CloudflareState(
      account = store.read(ACCOUNT, CloudflareAccount.serializer()).takeIf { login.isIn },
      apps = store.read(APPS, NAMES).orEmpty(),
    ),
  )
  val state: StateFlow<CloudflareState> = _state.asStateFlow()

  /** An app that can go on, to be brought to the front again. */
  val goesOn: SharedFlow<String> get() = _goesOn
  private val _goesOn = MutableSharedFlow<String>(extraBufferCapacity = 1)

  private var work: Job? = null
  private var wants: String? = null
  /** What comes after signing in, before an app goes on. */
  private var settling: Job? = null
  private var removed = store.read(REMOVED, NAMES).orEmpty()

  /** [forApp] asked for it, and goes on with it. */
  fun signIn(browser: CloudBrowser, forApp: String? = null) {
    if (_state.value.signingIn) return
    wants = forApp
    _state.update { it.copy(signingIn = true, error = null, choices = emptyList()) }
    work = scope.launch {
      try {
        login.signIn(browser)
        val all = accounts()
        val before = own.state.value.access?.accountId
        when {
          all.isEmpty() -> throw SetupException("Cloudflare didn't give Coco Cloud an account to work with. Sign in again and choose one.")
          all.size == 1 -> use(all.single())
          else -> all.firstOrNull { it.id == before }?.let(::use) ?: _state.update { it.copy(choices = all) }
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
    setUpOwn()
    settling?.cancel()
    settling = scope.launch {
      ownIsDone()
      if (!own.state.value.run { access != null && error == null && ai?.text == null }) return@launch
      _state.update { it.copy(asksAi = true) }
      _state.first { !it.asksAi }
    }
    wants?.let { wants = null; letIn(it) }
  }

  private suspend fun ownIsDone() = own.state.first { !it.busy && it.byHand == null }

  /** AI is chosen, or can wait: it is asked once, and stays on Coco's page. */
  fun aiIsAnswered() = _state.update { it.copy(asksAi = false) }

  /** Coco's own server, which receives the notifications. */
  fun setUpOwn() = _state.value.account?.let { own.connect(CloudAccess(it.id, it.name)) }

  /** Neither Coco nor any app gets in any more. Their servers and data stay, and so does who is signed in there. */
  suspend fun signOut() {
    store.write(ACCOUNT, null, CloudflareAccount.serializer())
    keep(emptySet())
    _state.value = CloudflareState()
    login.signOut()
  }

  /** For Coco's own calls and the apps'. */
  suspend fun token(): String = login.token() ?: throw NotLetInException().also {
    if (_state.value.account != null) {
      store.write(ACCOUNT, null, CloudflareAccount.serializer())
      _state.update { it.copy(account = null, ended = true) }
    }
  }

  // ---------- The other apps ----------

  /** What the app [caller] may work on. Its server isn't set up while Coco is setting up its own: both bring Coco Auth. */
  fun accessFor(caller: String): CloudAccess? {
    val account = _state.value.account?.takeIf { caller !in removed && !own.state.value.busy } ?: return null
    note(caller)
    return CloudAccess(account.id, account.name, tookOver = own.state.value.access?.tookOver == true)
  }

  suspend fun tokenFor(caller: String): String? {
    if (caller in removed) return null
    return runCatching { token() }.onSuccess { note(caller) }.getOrElse { if (it is NotLetInException) null else throw it }
  }

  /** The person turns on Coco Cloud in [caller]. Signed in here, that is all there is to it; else they are asked to, once Coco is opened. */
  fun ask(caller: String): CloudAccess? {
    if (_state.value.account != null) putBack(caller)
    accessFor(caller)?.let { return it }
    _state.update { it.copy(asking = caller) }
    if (_state.value.account != null) letIn(caller)
    return null
  }

  /** [app] can go on once Coco's own server is done, or isn't wanted. */
  private fun letIn(app: String) {
    putBack(app)
    note(app)
    scope.launch {
      settling?.join()
      ownIsDone()
      _state.update { it.copy(asking = null) }
      _goesOn.emit(app)
    }
  }

  fun notNow() = _state.update { it.copy(asking = null) }

  /** Until the person turns on Coco Cloud there again. */
  fun takeBack(app: String) {
    removed = removed + app
    store.write(REMOVED, removed, NAMES)
    keep(_state.value.apps - app)
  }

  private fun putBack(app: String) {
    if (app !in removed) return
    removed = removed - app
    store.write(REMOVED, removed, NAMES)
  }

  private fun note(app: String) {
    if (app !in _state.value.apps) keep(_state.value.apps + app)
  }

  private fun keep(apps: Set<String>) {
    store.write(APPS, apps, NAMES)
    _state.update { it.copy(apps = apps) }
  }

  private companion object {
    const val ACCOUNT = "account"
    const val APPS = "apps"
    const val REMOVED = "removed"
    val NAMES = SetSerializer(String.serializer())
  }
}

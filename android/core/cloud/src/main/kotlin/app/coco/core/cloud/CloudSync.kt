package app.coco.core.cloud

import android.content.Context
import android.util.Log
import app.coco.core.auth.AuthErrors
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.KeystoreTokenCipher
import app.coco.core.auth.SealedStore
import app.coco.core.auth.ServerUrls
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.CocoHttp
import app.coco.core.network.ServerRefusal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Coco Cloud signed this app in to the person's server. [accountName]: whose Cloudflare account it is on, where Coco Cloud knows that. */
@Serializable
data class CloudAccess(
  val accountName: String? = null,
  /** The owner of a server that Coco Cloud installed has none. */
  val hasPassword: Boolean = true,
)

/** What Coco Cloud gives an app: where it and Coco Auth are, and a [code] that signs it in once. */
@Serializable
data class Connection(val authUrl: String, val serverUrl: String, val code: String, val access: CloudAccess)

data class CloudState(
  /** Null: not signed in, or not by Coco Cloud. */
  val access: CloudAccess? = null,
  /** What is being done right now. */
  val step: String? = null,
  val error: String? = null,
  /** What the server said last. Null: not asked yet. */
  val info: ServerInfo? = null,
) {
  val busy get() = step != null
  val ai get() = info?.ai
}

/**
 * The person's server as an app sees it: signed in to by Coco Cloud ([connect]), and what works on it ([check]). It lives as
 * long as the app and not as a screen, so that turning the phone or leaving the page breaks nothing.
 */
class CloudSync internal constructor(
  private val account: CocoAccount,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val ask: suspend () -> ServerInfo,
) {
  private val _state = MutableStateFlow(CloudState(access = store.read(KEY, CloudAccess.serializer())))
  val state: StateFlow<CloudState> = _state.asStateFlow()

  /** Signs in where Coco Cloud says. [afterSignIn] is the app's own part of that. */
  fun connect(to: Connection, afterSignIn: suspend (AuthUser) -> Unit = {}) {
    if (_state.value.busy) return
    _state.update { it.copy(step = "Signing in", error = null) }
    scope.launch {
      try {
        account.servers = ServerUrls(to.authUrl, to.serverUrl)
        val user = account.signInWithCode(to.code)
        store.write(KEY, to.access, CloudAccess.serializer())
        _state.update { it.copy(access = to.access) }
        look()
        afterSignIn(user)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Not signed in", e)
        _state.update { it.copy(error = AuthErrors.describe(e, CLOUD)) }
      }
    }.also { job -> job.invokeOnCompletion { _state.update { it.copy(step = null) } } } // also when given up before it began
  }

  /** At the app's start, and back from Coco Cloud, where something may have been changed. */
  fun check() {
    if (account.isSignedIn) scope.launch { look() }
  }

  private suspend fun look() {
    try {
      val info = ask()
      _state.update { it.copy(info = info) }
      if (info.apps[account.app]?.on == true && ServerRefusal.now.value == ServerRefusal.Off) ServerRefusal.over()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("CocoCloud", "Couldn't look at the server", e) // offline: what was known stays
    }
  }

  /** Signed out: the server stays, the app just has no more to do with it. */
  fun forget() {
    store.write(KEY, null, CloudAccess.serializer())
    _state.value = CloudState()
  }

  /** What went wrong isn't gone on with. */
  fun dismiss() = _state.update { it.copy(error = null) }

  companion object {
    private const val KEY = "access"

    @Volatile private var instance: CloudSync? = null

    /** Null in an app without a server. */
    val sharedOrNull: CloudSync? get() = instance
    val shared: CloudSync get() = instance ?: error("CloudSync.init wasn't called in Application.onCreate")

    /** In Application.onCreate, after CocoAuth.init. */
    fun init(context: Context, account: CocoAccount): CloudSync {
      instance?.let { return it }
      val engine = CocoHttp.engine()
      return CloudSync(
        account,
        SealedStore(SharedPreferencesStore(context, "coco_cloud"), KeystoreTokenCipher()),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
      ) { serverInfo(account.servers.serverUrl, account, engine) }.also { instance = it }
    }
  }
}

package app.coco.core.cloud

import android.content.Context
import android.util.Log
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.KeystoreTokenCipher
import app.coco.core.auth.SealedStore
import app.coco.core.auth.ServerUrls
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.CocoHttp
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException

/** The person's Cloudflare account, where the app looks after the server. How it gets in is only Coco's to know ([CocoHub]). */
@Serializable
data class CloudAccess(
  val accountId: String,
  val accountName: String,
  val updatesItself: Boolean = true,
  /** The server was set up by hand, and the person let the apps take it over. Its owner has a password. */
  val tookOver: Boolean = false,
)

private const val ASKING = "Asking Cloudflare"

data class CloudState(
  /** Null: no server set up by this app. */
  val access: CloudAccess? = null,
  /** This account has a server that was set up by hand: may the app take it over? */
  val byHand: CloudflareAccount? = null,
  /** What is being done right now. */
  val step: String? = null,
  val error: String? = null,
  /** Coco doesn't let the app in to Cloudflare (any more). */
  val locked: Boolean = false,
  /** The server is older than the app. */
  val outdated: Boolean = false,
  /** Who does what the apps use AI for. Null: not looked at yet. */
  val ai: AiSetting? = null,
  /** Whether the server keeps files, as far as it was looked at. Null: not known, or not up to the person. */
  val files: Boolean? = null,
) {
  val busy get() = step != null
}

/**
 * The person's own server, as the app sees it: set up ([connect]), signed in to, and kept up to date ([check]). It lives as
 * long as the app and not as a screen, so that turning the phone or leaving the page breaks nothing.
 */
class CloudSync internal constructor(
  private val account: CocoAccount,
  private val worker: String,
  private val clientName: String,
  private val files: BundleFiles,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val api: CloudflareApi,
  private val answers: suspend (String) -> Boolean,
  private val checkAi: suspend (AiPart, AiChoice.Own, String) -> Unit,
) {
  private val _state = MutableStateFlow(CloudState(access = store.read(KEY, CloudAccess.serializer())))
  val state: StateFlow<CloudState> = _state.asStateFlow()

  /** One at a time at the servers. */
  private val turn = Mutex()
  private var afterSignIn: suspend (AuthUser) -> Unit = {}

  /**
   * Sets up the server on the account Coco lets this app in to, and signs in to it. [afterSignIn] is the app's own part of that.
   * With [CloudAccess.tookOver] the person agreed to it for all apps on that account.
   */
  fun connect(to: CloudAccess, afterSignIn: suspend (AuthUser) -> Unit = {}) = run(ASKING) {
    this.afterSignIn = afterSignIn
    setUp(CloudflareAccount(to.accountId, to.accountName), to.tookOver || _state.value.access?.run { accountId == to.accountId && tookOver } == true)
  }

  /** The person agreed that the app takes over the server it found ([CloudState.byHand]). */
  fun takeOver() {
    val chosen = _state.value.byHand ?: return
    run(ASKING) { setUp(chosen, takeOver = true) }
  }

  /** Whoever is signed in stays so, with the server they have: then this is only about who looks after it. */
  private suspend fun setUp(chosen: CloudflareAccount, takeOver: Boolean = false) {
    val signedInTo = account.servers.takeIf { account.isSignedIn }
    val setup = setup(chosen.id, takeOver, signedInTo)
    var found = false
    val at = try {
      // One that is there is signed in to at once; bringing it up to date can wait.
      (if (signedInTo == null) setup.find(worker) else null)?.also { found = true } ?: setup.setUp(worker, ::say)
    } catch (_: SetUpByHandException) {
      _state.update { it.copy(byHand = chosen) }
      return
    }
    val access = CloudAccess(chosen.id, chosen.name, _state.value.access?.updatesItself != false, takeOver)
    if (signedInTo == null) {
      say("Signing in")
      account.servers = ServerUrls(at.auth, at.server)
      val user = account.signInWithSession(setup.signIn(worker, clientName))
      keep(access)
      look(setup)
      afterSignIn(user)
    } else {
      keep(access)
      look(setup)
    }
    _state.update { it.copy(byHand = null, outdated = false, locked = false) }
    if (found) scope.launch { catchUp(setup) }
  }

  /** Unseen: the person is in the app by now. When it doesn't work, the next start does it ([check]). */
  private suspend fun catchUp(setup: ServerSetup) = turn.withLock {
    try {
      setup.setUp(worker)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("CocoCloud", "The server isn't up to date yet", e)
      _state.update { it.copy(outdated = true) }
    }
  }

  private suspend fun look(setup: ServerSetup) = coroutineScope {
    val ais = async { setup.ai() }
    val files = setup.keepsFiles(worker)
    val ai = ais.await()
    _state.update { it.copy(ai = ai, files = files) }
  }

  /** At the app's start: looks whether the server is older than the app, and brings it up to date if the person lets it. */
  fun check() {
    val access = _state.value.access ?: return
    scope.launch {
      try {
        val setup = setup(access.accountId)
        val outdated = setup.isOutdated(worker) ?: return@launch
        look(setup)
        _state.update { it.copy(outdated = outdated, locked = false) }
        if (outdated && access.updatesItself) update()
      } catch (e: CancellationException) {
        throw e
      } catch (_: NotLetInException) {
        _state.update { it.copy(locked = true) }
      } catch (e: Exception) {
        Log.w("CocoCloud", "Couldn't look at the server", e) // offline: the next start asks again
      }
    }
  }

  /** Back from Coco Hub, where AI may have been chosen. */
  fun lookAgain() {
    val access = _state.value.access ?: return
    scope.launch {
      try {
        look(setup(access.accountId))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Couldn't look at the server", e) // what was known stays
      }
    }
  }

  fun update() {
    val access = _state.value.access ?: return
    run("Updating your server") {
      setup(access.accountId, access.tookOver).setUp(worker, ::say)
      _state.update { it.copy(outdated = false) }
    }
  }

  /**
   * Chooses who does [part], for every app on this server. [secret], a key or the login of ChatGPT, goes to the server and isn't
   * kept here; null leaves the one that is there.
   */
  fun setAi(part: AiPart, choice: AiChoice, secret: String? = null) {
    val access = _state.value.access ?: return
    run(if (choice is AiChoice.Own) "Asking the AI service" else "Setting up AI") {
      if (choice is AiChoice.Own && secret != null) checkAi(part, choice, secret)
      val setup = setup(access.accountId, access.tookOver)
      setup.setAi(worker, part, choice, secret, ::say)
      _state.update { it.copy(ai = (it.ai ?: AiSetting()).with(part, choice), outdated = false) }
    }
  }

  /** Gives the server a place for files. */
  fun keepFiles() {
    val access = _state.value.access ?: return
    run(ASKING) {
      setup(access.accountId, access.tookOver).keepFiles(worker, ::say)
      _state.update { it.copy(files = true, outdated = false) }
    }
  }

  fun setUpdatesItself(on: Boolean) = _state.value.access?.let { keep(it.copy(updatesItself = on)) }

  /** Signed out: the server stays, the app just has no more to do with it. */
  fun forget() {
    store.write(KEY, null, CloudAccess.serializer())
    _state.value = CloudState()
  }

  /** What was found or went wrong isn't gone on with. */
  fun dismiss() = _state.update { it.copy(error = null, byHand = null) }

  private fun keep(access: CloudAccess) {
    store.write(KEY, access, CloudAccess.serializer())
    _state.update { it.copy(access = access, locked = false) }
  }

  private fun say(step: String) = _state.update { it.copy(step = step) }

  private fun setup(accountId: String, takeOver: Boolean = false, signedInTo: ServerUrls? = null) =
    ServerSetup(api, accountId, files, takeOver = takeOver, signedInTo = signedInTo, answers = answers)

  private fun run(first: String, block: suspend () -> Unit) {
    if (_state.value.busy) return
    _state.update { it.copy(step = first, error = null) }
    scope.launch {
      try {
        turn.withLock { block() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Set-up stopped", e)
        _state.update { it.copy(error = describe(e), locked = e is NotLetInException) }
      }
    }.also { job -> job.invokeOnCompletion { _state.update { it.copy(step = null) } } } // also when given up before it began
  }

  private fun describe(e: Exception): String = when {
    e is SetupException -> e.message!!
    e is CloudflareException && (e.status == 401 || e.code == 10000) -> "Cloudflare says the app may not do this. Sign in to Cloudflare again in Coco Hub and allow everything it asks for."
    e is CloudflareException -> "Cloudflare refused: ${e.message}"
    e is IOException -> "No connection. Nothing is lost: try again and it goes on where it stopped."
    else -> e.message ?: e.toString()
  }

  companion object {
    private const val KEY = "access"

    @Volatile private var instance: CloudSync? = null

    /** Null in an app without a server of its own. */
    val sharedOrNull: CloudSync? get() = instance
    val shared: CloudSync get() = instance ?: error("CloudSync.init wasn't called in Application.onCreate")

    /** In Application.onCreate, after CocoAuth.init. [worker] is the one coco.server packed. [token] is Coco's own only in Coco. */
    fun init(context: Context, account: CocoAccount, worker: String, token: suspend () -> String = CocoHub(context.applicationContext)::token): CloudSync {
      instance?.let { return it }
      val engine: HttpClientEngine = CocoHttp.engine()
      val store = SealedStore(SharedPreferencesStore(context, "coco_cloud"), KeystoreTokenCipher())
      val files = BundleFiles.of(context.applicationContext)
      return CloudSync(
        account, worker, "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
        files,
        store,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        CloudflareApi(token, engine),
        answers = { url -> runCatching { CocoHttp.client(url, engine).get("health") }.isSuccess },
        checkAi = { part, own, key -> checkAi(part, own, key, engine) },
      ).also { instance = it }
    }
  }
}

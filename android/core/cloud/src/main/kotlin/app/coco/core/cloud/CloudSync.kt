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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException

/** The person's Cloudflare account, where the app looks after the server. How it gets in is only [CloudLogin]'s to know. */
@Serializable
data class CloudAccess(
  val accountId: String,
  val accountName: String,
  val updatesItself: Boolean = true,
  /** The server was set up by hand, and the person let the apps take it over. Its owner has a password. */
  val tookOver: Boolean = false,
)

private const val WAITING = "Waiting for you at Cloudflare"
private const val ASKING = "Asking Cloudflare"

data class CloudState(
  /** Null: no server set up by this app. */
  val access: CloudAccess? = null,
  /** The person let the app in to several accounts: which one? */
  val choices: List<CloudflareAccount> = emptyList(),
  /** This account has a server that was set up by hand: may the app take it over? */
  val byHand: CloudflareAccount? = null,
  /** What is being done right now. */
  val step: String? = null,
  val error: String? = null,
  /** Cloudflare doesn't let the app in any more. */
  val signInAgain: Boolean = false,
  /** The server is older than the app. */
  val outdated: Boolean = false,
  /** What answers the AI features, as far as it was looked at. Null: not chosen yet. */
  val ai: AiChoice? = null,
  /** Whether the server keeps files, as far as it was looked at. Null: not known, or not up to the person. */
  val files: Boolean? = null,
) {
  val busy get() = step != null

  /** The person is at Cloudflare's page in the browser. */
  val waiting get() = step == WAITING
}

/**
 * The person's own server, as the app sees it: set up ([connect]), signed in to, and kept up to date ([check]). It lives as
 * long as the app and not as a screen, so that turning the phone or looking at Cloudflare in between breaks nothing.
 */
class CloudSync internal constructor(
  private val account: CocoAccount,
  private val worker: String,
  private val clientName: String,
  private val files: BundleFiles,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val login: CloudLogin,
  private val api: CloudflareApi,
  private val answers: suspend (String) -> Boolean,
  private val checkAi: suspend (AiChoice.Own, String) -> Unit,
) {
  private val _state = MutableStateFlow(CloudState(access = store.read(KEY, CloudAccess.serializer())))
  val state: StateFlow<CloudState> = _state.asStateFlow()

  private var working: Job? = null
  private var afterSignIn: suspend (AuthUser) -> Unit = {}

  /** The person turned down what was found, or it didn't work: the next try is at Cloudflare's page, maybe with another account. */
  private var startOver = false

  /** For another Coco app on this phone ([CloudLoginProvider]). */
  internal suspend fun lend(files: Boolean): String? = login.own(files)

  /**
   * Lets the app in to the person's Cloudflare account: with the sign-in of another Coco app on this phone, or on Cloudflare's
   * page in [browser]. Then sets up the server there and signs in to it. [afterSignIn] is the app's own part of that. [like] is what another Coco app on this phone has
   * ([PhoneSettings] in core:onboarding): the same account, without asking which.
   */
  fun signIn(browser: CloudBrowser, like: CloudAccess? = null, afterSignIn: suspend (AuthUser) -> Unit = {}) = run(ASKING) {
    this.afterSignIn = afterSignIn
    val again = _state.value.signInAgain
    if (again) login.signOut()
    if (!login.isIn && (again || startOver || !login.othersAreIn())) {
      say(WAITING)
      login.signIn(browser)
      say(ASKING)
    }
    val accounts = api.accounts()
    val known = (_state.value.access ?: like)?.takeIf { k -> accounts.any { it.id == k.accountId } }
    when {
      accounts.isEmpty() -> throw SetupException("Cloudflare didn't give the app an account to work with. Sign in again and choose one.")
      known != null -> setUp(CloudflareAccount(known.accountId, known.accountName), known.tookOver)
      accounts.size == 1 -> setUp(accounts.single())
      else -> _state.update { it.copy(choices = accounts) }
    }
  }

  /** The person came back without signing in. */
  fun stopWaiting() {
    if (_state.value.waiting) working?.cancel()
  }

  fun choose(chosen: CloudflareAccount) = run(ASKING) { setUp(chosen) }

  /** The person agreed that the app takes over the server it found ([CloudState.byHand]). */
  fun takeOver() {
    val chosen = _state.value.byHand ?: return
    run(ASKING) { setUp(chosen, takeOver = true) }
  }

  /** Whoever is signed in stays so, with the server they have: then this is only about who looks after it. */
  private suspend fun setUp(chosen: CloudflareAccount, takeOver: Boolean = false) {
    val signedInTo = account.servers.takeIf { account.isSignedIn }
    val setup = setup(chosen.id, takeOver, signedInTo)
    val at = try {
      setup.setUp(worker, ::say)
    } catch (_: SetUpByHandException) {
      _state.update { it.copy(choices = emptyList(), byHand = chosen) }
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
    _state.update { it.copy(choices = emptyList(), byHand = null, outdated = false, signInAgain = false) }
  }

  private suspend fun look(setup: ServerSetup) {
    val ai = setup.ai()
    val files = setup.keepsFiles(worker)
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
        _state.update { it.copy(outdated = outdated) }
        if (outdated && access.updatesItself) update()
      } catch (e: CancellationException) {
        throw e
      } catch (_: SignInAgainException) {
        _state.update { it.copy(signInAgain = true) }
      } catch (e: Exception) {
        Log.w("CocoCloud", "Couldn't look at the server", e) // offline: the next start asks again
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

  /** Chooses what answers the AI features, for every app on this server. The [key] goes to the server and isn't kept here. */
  fun setAi(choice: AiChoice, key: String = "") {
    val access = _state.value.access ?: return
    run(if (choice is AiChoice.Own) "Asking the AI service" else "Setting up AI") {
      if (choice is AiChoice.Own) checkAi(choice, key)
      setup(access.accountId, access.tookOver).setAi(worker, choice, key, ::say)
      _state.update { it.copy(ai = choice, outdated = false) }
    }
  }

  /** Gives the server a place for files, with a sign-in at Cloudflare that covers them: one of a Coco app on this phone, or a new one. */
  fun keepFiles(browser: CloudBrowser) {
    val access = _state.value.access ?: return
    run(ASKING) {
      login.turningOnFiles = true
      try {
        if (startOver || login.own(files = true) == null && !login.othersAreIn()) {
          say(WAITING)
          login.signIn(browser)
          say(ASKING)
        }
        if (api.accounts().none { it.id == access.accountId }) {
          startOver = true
          login.signOut()
          throw SignInAgainException("Your server is on the account ${access.accountName}, and that isn't the one you chose. Sign in again and choose it.")
        }
        startOver = false
        setup(access.accountId, access.tookOver).keepFiles(worker, ::say)
        _state.update { it.copy(files = true, outdated = false, signInAgain = false) }
      } finally {
        login.turningOnFiles = false
      }
    }
  }

  fun setUpdatesItself(on: Boolean) = _state.value.access?.let { keep(it.copy(updatesItself = on)) }

  /** Signed out: the server stays, the app just has no more to do with it. */
  fun forget() {
    store.write(KEY, null, CloudAccess.serializer())
    _state.value = CloudState()
    scope.launch { login.signOut() }
  }

  fun dismiss() {
    stopWaiting()
    // Another account may be wanted next time.
    if (_state.value.access == null) {
      startOver = true
      if (login.isIn) scope.launch { login.signOut() }
    }
    _state.update { it.copy(error = null, choices = emptyList(), byHand = null) }
  }

  private fun keep(access: CloudAccess) {
    startOver = false
    store.write(KEY, access, CloudAccess.serializer())
    _state.update { it.copy(access = access) }
  }

  private fun say(step: String) = _state.update { it.copy(step = step) }

  private fun setup(accountId: String, takeOver: Boolean = false, signedInTo: ServerUrls? = null) =
    ServerSetup(api, accountId, files, takeOver = takeOver, signedInTo = signedInTo, answers = answers)

  private fun run(first: String, block: suspend () -> Unit) {
    if (_state.value.busy) return
    _state.update { it.copy(step = first, error = null) }
    working = scope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Set-up stopped", e)
        // Without a server yet, the next try starts at Cloudflare's page again: it may be another account.
        if (_state.value.access == null && e !is IOException) {
          startOver = true
          login.signOut()
        }
        _state.update { it.copy(error = describe(e), signInAgain = it.access != null && (e is SignInAgainException || e is CloudflareException && (e.status == 401 || e.code == 10000))) }
      }
    }.also { job -> job.invokeOnCompletion { _state.update { it.copy(step = null) } } } // also when given up before it began
  }

  private fun describe(e: Exception): String = when {
    e is SetupException -> e.message!!
    e is CloudflareException && (e.status == 401 || e.code == 10000) -> "Cloudflare says the app may not do this. Sign in again and allow everything it asks for."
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

    /** In Application.onCreate, after CocoAuth.init. [worker] is the one coco.server packed: the app's folder. */
    fun init(context: Context, account: CocoAccount, worker: String, clientName: String = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"): CloudSync {
      instance?.let { return it }
      val engine: HttpClientEngine = CocoHttp.engine()
      val store = SealedStore(SharedPreferencesStore(context, "coco_cloud"), KeystoreTokenCipher())
      val files = BundleFiles.of(context.applicationContext)
      val login = CloudLogin(store, engine, context.packageName, PhoneLogins(context.applicationContext), alwaysFiles = { files.bundle(worker).buckets.any { !it.optional } })
      return CloudSync(
        account, worker, clientName,
        files,
        store,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        login, CloudflareApi(login::token, engine),
        answers = { url -> runCatching { CocoHttp.client(url, engine).get("health") }.isSuccess },
        checkAi = { own, key -> checkAi(own, key, engine) },
      ).also { instance = it }
    }
  }
}

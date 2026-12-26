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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException
import java.net.URLEncoder

/** The app's way in to the person's Cloudflare account, kept to bring the server up to date with the app. */
@Serializable
data class CloudAccess(
  val token: String,
  val accountId: String,
  val accountName: String,
  val updatesItself: Boolean = true,
  /** The server was set up by hand, and the person let the apps take it over. Its owner has a password. */
  val tookOver: Boolean = false,
)

data class CloudState(
  /** Null: no server set up by this app. */
  val access: CloudAccess? = null,
  /** The token leads to several accounts: which one? */
  val choices: List<CloudflareAccount> = emptyList(),
  /** This account has a server that was set up by hand: may the app take it over? */
  val byHand: CloudflareAccount? = null,
  /** What is being done right now. */
  val step: String? = null,
  val error: String? = null,
  /** The server is older than the app. */
  val outdated: Boolean = false,
  /** What answers the AI features, as far as it was looked at. Null: not chosen yet. */
  val ai: AiChoice? = null,
) {
  val busy get() = step != null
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
  private val api: (String) -> CloudflareApi,
  private val answers: suspend (String) -> Boolean,
  private val checkAi: suspend (AiChoice.Own, String) -> Unit,
) {
  private val _state = MutableStateFlow(CloudState(access = store.read(KEY, CloudAccess.serializer())))
  val state: StateFlow<CloudState> = _state.asStateFlow()

  private var token = ""
  private var afterSignIn: suspend (AuthUser) -> Unit = {}

  /** Cloudflare's own page for making a token, with what is needed filled in. */
  val tokenPage: String by lazy {
    val rights = buildList {
      add("workers_scripts"); add("d1")
      if (files.bundle(worker).buckets.isNotEmpty()) add("workers_r2")
    }.map { """{"key":"$it","type":"edit"}""" } + """{"key":"account_settings","type":"read"}"""
    fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=${enc(rights.joinToString(",", "[", "]"))}&accountId=%2A&zoneId=all&name=${enc("Coco ${worker.replaceFirstChar(Char::uppercase)}")}"
  }

  /** Sets up the server with [pasted], a token of Cloudflare's, and signs in. [afterSignIn] is the app's own part of that. */
  fun connect(pasted: String, afterSignIn: suspend (AuthUser) -> Unit) = run("Asking Cloudflare") {
    token = pasted.trim()
    this.afterSignIn = afterSignIn
    if (!TOKEN.matches(token)) throw SetupException("That isn't a token. Copy the long line Cloudflare shows after \"Create Token\".")
    val accounts = api(token).accounts()
    when (accounts.size) {
      0 -> throw SetupException("This token doesn't lead to a Cloudflare account. Make it again from here, without changing its permissions.")
      1 -> setUp(accounts.single())
      else -> _state.update { it.copy(choices = accounts) }
    }
  }

  /** The same with what another Coco app on this phone was given ([PhoneSettings] in core:onboarding). */
  fun connect(access: CloudAccess, afterSignIn: suspend (AuthUser) -> Unit) = run("Asking Cloudflare") {
    token = access.token
    this.afterSignIn = afterSignIn
    setUp(CloudflareAccount(access.accountId, access.accountName), access.tookOver)
  }

  fun choose(chosen: CloudflareAccount) = run("Asking Cloudflare") { setUp(chosen) }

  /** The person agreed that the app takes over the server it found ([CloudState.byHand]). */
  fun takeOver() {
    val chosen = _state.value.byHand ?: return
    run("Asking Cloudflare") { setUp(chosen, takeOver = true) }
  }

  /** Whoever is signed in stays so, with the server they have: then this is only about who looks after it. */
  private suspend fun setUp(chosen: CloudflareAccount, takeOver: Boolean = false) {
    val signedInTo = account.servers.takeIf { account.isSignedIn }
    val setup = setup(token, chosen.id, takeOver, signedInTo)
    val at = try {
      setup.setUp(worker, ::say)
    } catch (_: SetUpByHandException) {
      _state.update { it.copy(choices = emptyList(), byHand = chosen) }
      return
    }
    val access = CloudAccess(token, chosen.id, chosen.name, tookOver = takeOver)
    if (signedInTo == null) {
      say("Signing in")
      account.servers = ServerUrls(at.auth, at.server)
      val user = account.signInWithSession(setup.signIn(worker, clientName))
      keep(access)
      val ai = setup.ai()
      afterSignIn(user)
      _state.update { it.copy(ai = ai) }
    } else {
      keep(access)
      val ai = setup.ai()
      _state.update { it.copy(ai = ai) }
    }
    _state.update { it.copy(choices = emptyList(), byHand = null, outdated = false) }
  }

  /** At the app's start: looks whether the server is older than the app, and brings it up to date if the person lets it. */
  fun check() {
    val access = _state.value.access ?: return
    scope.launch {
      try {
        val setup = setup(access.token, access.accountId)
        val outdated = setup.isOutdated(worker) ?: return@launch
        val ai = setup.ai()
        _state.update { it.copy(outdated = outdated, ai = ai) }
        if (outdated && access.updatesItself) update()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Couldn't look at the server", e) // offline, or the token was taken back: the next start asks again
      }
    }
  }

  fun update() {
    val access = _state.value.access ?: return
    run("Updating your server") {
      setup(access.token, access.accountId, access.tookOver).setUp(worker, ::say)
      _state.update { it.copy(outdated = false) }
    }
  }

  /** Chooses what answers the AI features, for every app on this server. The [key] goes to the server and isn't kept here. */
  fun setAi(choice: AiChoice, key: String = "") {
    val access = _state.value.access ?: return
    run(if (choice is AiChoice.Own) "Asking the AI service" else "Setting up AI") {
      if (choice is AiChoice.Own) checkAi(choice, key)
      setup(access.token, access.accountId, access.tookOver).setAi(worker, choice, key, ::say)
      _state.update { it.copy(ai = choice, outdated = false) }
    }
  }

  fun setUpdatesItself(on: Boolean) = _state.value.access?.let { keep(it.copy(updatesItself = on)) }

  /** Signed out: the server stays, the app just has no more to do with it. */
  fun forget() {
    store.write(KEY, null, CloudAccess.serializer())
    _state.value = CloudState()
  }

  fun dismiss() = _state.update { it.copy(error = null, choices = emptyList(), byHand = null) }

  private fun keep(access: CloudAccess) {
    store.write(KEY, access, CloudAccess.serializer())
    _state.update { it.copy(access = access) }
  }

  private fun say(step: String) = _state.update { it.copy(step = step) }

  private fun setup(token: String, accountId: String, takeOver: Boolean = false, signedInTo: ServerUrls? = null) =
    ServerSetup(api(token), accountId, files, takeOver = takeOver, signedInTo = signedInTo, answers = answers)

  private fun run(first: String, block: suspend () -> Unit) {
    if (_state.value.busy) return
    _state.update { it.copy(step = first, error = null) }
    scope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Set-up stopped", e)
        _state.update { it.copy(error = describe(e)) }
      } finally {
        _state.update { it.copy(step = null) }
      }
    }
  }

  private fun describe(e: Exception): String = when {
    e is SetupException -> e.message!!
    e is CloudflareException && (e.status == 401 || e.code == 1000 || e.code == 10000) ->
      "Cloudflare doesn't accept this token, or it is missing a permission. Make it again from here, without changing its permissions."
    e is CloudflareException && e.status == 400 && e.code == 6003 -> "That isn't a token of Cloudflare's. Copy it again."
    e is CloudflareException -> "Cloudflare refused: ${e.message}"
    e is IOException -> "No connection. Nothing is lost: try again and it goes on where it stopped."
    else -> e.message ?: e.toString()
  }

  companion object {
    private const val KEY = "access"
    private val TOKEN = Regex("[A-Za-z0-9_-]{20,200}")

    @Volatile private var instance: CloudSync? = null

    /** Null in an app without a server of its own. */
    val sharedOrNull: CloudSync? get() = instance
    val shared: CloudSync get() = instance ?: error("CloudSync.init wasn't called in Application.onCreate")

    /** In Application.onCreate, after CocoAuth.init. [worker] is the one coco.server packed: the app's folder. */
    fun init(context: Context, account: CocoAccount, worker: String, clientName: String = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"): CloudSync {
      instance?.let { return it }
      val engine: HttpClientEngine = CocoHttp.engine()
      return CloudSync(
        account, worker, clientName,
        BundleFiles.of(context.applicationContext),
        SealedStore(SharedPreferencesStore(context, "coco_cloud"), KeystoreTokenCipher()),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        api = { token -> CloudflareApi({ token }, engine) },
        answers = { url -> runCatching { CocoHttp.client(url, engine).get("health") }.isSuccess },
        checkAi = { own, key -> checkAi(own, key, engine) },
      ).also { instance = it }
    }
  }
}

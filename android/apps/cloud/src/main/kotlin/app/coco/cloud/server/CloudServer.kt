package app.coco.cloud.server

import android.util.Log
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.SealedStore
import app.coco.core.auth.ServerUrls
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.Connection
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.cloud.ServerInfo
import app.coco.core.cloud.serverInfo
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import io.ktor.http.isSuccess
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** What is remembered of the server. */
@Serializable
data class KnownServer(
  /** Null: not known, the person signed in by its address. */
  val address: String? = null,
  val hasPassword: Boolean = true,
  /** A newer version is put on it by itself. */
  val updatesItself: Boolean = true,
)

data class ServerState(
  val known: KnownServer = KnownServer(),
  /** What the server said last. Null: not asked yet, or it is one from before `/info`. */
  val info: ServerInfo? = null,
  val ai: AiChoices? = null,
  /** The newest version there is. */
  val newest: Long? = null,
  /** What is being done on the account right now. It takes a while, and nothing else is done meanwhile. */
  val step: String? = null,
  /** Something small is being set. */
  val saving: Boolean = false,
  val error: String? = null,
  /** Just set up, and nobody has chosen yet what does the AI. */
  val asksAi: Boolean = false,
) {
  val busy get() = step != null || saving
  val outdated get() = info != null && newest != null && info.server < newest
}

/** Cloudflare's sign-in is over, or never was. */
class NotSignedInException : Exception("Not signed in to Cloudflare")

/** The sign-in at Cloudflare, as far as the server needs it. */
interface CloudflareAccess {
  /** The account it is on. Null: not signed in. */
  val account: CloudflareAccount?

  suspend fun token(): String
}

/**
 * The person's server, which this app alone installs, updates and sets (docs/ONE_SERVER.md). It lives as long as the app and not as a
 * screen, so that turning the phone or leaving the page breaks nothing.
 */
class CloudServer internal constructor(
  private val account: CocoAccount,
  private val cloudflare: CloudflareAccess,
  private val releases: ServerReleases,
  private val store: SealedStore,
  private val scope: CoroutineScope,
  private val engine: HttpClientEngine,
  private val clientName: String,
) {
  private val _state = MutableStateFlow(ServerState(known = store.read(KEY, KnownServer.serializer()) ?: KnownServer()))
  val state: StateFlow<ServerState> = _state.asStateFlow()

  /** One at a time. */
  private val turn = Mutex()
  private val api by lazy { HttpClient(engine) { expectSuccess = false; followRedirects = false } }

  // ---------- On the account ----------

  /** Signs in to the server on the person's Cloudflare account, which is set up first if there is none. */
  fun setUp() {
    if (account.isSignedIn) return check()
    run("Looking at your Cloudflare account") {
      val setup = setup() ?: return@run
      val there = setup.find()?.takeIf { runCatching { ask(it.address) }.getOrNull() is Answer.Version }
      signIn(setup, there ?: setup.install(download(), ::say))
      val fresh = there == null
      look()
      if (fresh && _state.value.ai?.text?.who == "") _state.update { it.copy(asksAi = true) }
    }
  }

  /** At the app's start: signs in to a server that is there. It never sets one up without being asked. */
  fun start() {
    if (account.isSignedIn || cloudflare.account == null || LEFT in store) return
    scope.launch {
      quietly {
        val setup = setup() ?: return@quietly
        turn.withLock { if (!account.isSignedIn) setup.find()?.let { signIn(setup, it); look() } }
      }
    }
  }

  private suspend fun signIn(setup: ServerSetup, there: ServerThere) {
    say("Signing in")
    val session = setup.signIn(there, account.app, clientName)
    account.servers = ServerUrls(there.addressOf("auth"), there.addressOf(account.place))
    account.signInWithSession(session.refreshToken)
    store.write(LEFT, null, KnownServer.serializer())
    keep(_state.value.known.copy(address = there.address, hasPassword = session.hasPassword))
  }

  fun update() = run("Updating your server") {
    updateNow(setup() ?: throw NotSignedInException())
  }

  private suspend fun updateNow(setup: ServerSetup) {
    val there = setup.find()
    if (there == null || !isOurs(there)) throw SetupException("The server you are signed in to isn't on this Cloudflare account. Nothing was changed.")
    setup.install(download(), ::say)
    keep(_state.value.known.copy(address = there.address))
    look()
  }

  /** The account may have another server than the one this app is signed in to. */
  private fun isOurs(there: ServerThere) = account.servers.serverUrl.trimEnd('/') == there.addressOf(account.place)

  private suspend fun download(): ServerBundle {
    say("Downloading your server")
    return releases.download()
  }

  /** Files take a card at Cloudflare, so they are apart. */
  fun keepFiles(on: Boolean) = run(if (on) "Turning on files" else "Turning off files") {
    val setup = setup() ?: throw NotSignedInException()
    if (on) setup.addFiles(releases.download().manifest.buckets) else setup.removeFiles()
    // Cloudflare takes a few seconds until every machine of it has the change.
    repeat(SEEN_TRIES) {
      look()
      if (_state.value.info?.files?.values?.all { it == on } == true) return@run
      delay(SEEN_PAUSE_MS)
    }
  }

  // ---------- What the server is told ----------

  /** At the app's start, once a day and back in the app. Brings the server up to date if the person lets it. */
  fun check() {
    if (account.isSignedIn) scope.launch { keepUp() }
  }

  suspend fun keepUp() = quietly {
    if (!account.isSignedIn) return@quietly
    look()
    if (_state.value.known.address == null) setup()?.find()?.takeIf(::isOurs)?.let { keep(_state.value.known.copy(address = it.address)) }
    val newest = releases.newest()
    _state.update { it.copy(newest = newest) }
    if (!_state.value.outdated || !_state.value.known.updatesItself) return@quietly
    val setup = setup() ?: return@quietly
    // Two that keep the same server up to date would undo each other's work.
    if (setup.find()?.byScript == true) return@quietly
    if (turn.tryLock()) try { updateNow(setup) } finally { turn.unlock(); say(null) }
  }

  private suspend fun look() {
    val info = serverInfo(account.servers.serverUrl, account, engine)
    _state.update { it.copy(info = info) }
    val ai = withApi(info) { ai() }
    _state.update { it.copy(ai = ai) }
  }

  fun turnApp(app: String, on: Boolean) = save {
    withApi { turn(app, on) }
    look()
  }

  fun chooseAi(part: AiPart, asked: AiAsked) = save {
    withApi { choose(part, asked) }
    look()
  }

  /** [login] goes to the server, which renews it from then on; nothing of it is kept here. */
  fun useChatGpt(part: AiPart, login: String) = save {
    val setup = setup() ?: throw SetupException("Sign in with Cloudflare first: your server's secrets are kept there.")
    setup.setChatGpt(login)
    for (tries in SEEN_TRIES downTo 0) {
      try {
        withApi { choose(part, AiAsked(AiChoice.CHATGPT)) }
        break
      } catch (e: ApiException) {
        // It hasn't seen the login yet.
        if (e.status != 409 || tries == 0) throw e
        delay(SEEN_PAUSE_MS)
      }
    }
    look()
  }

  fun aiIsAnswered() = _state.update { it.copy(asksAi = false) }

  // ---------- The other apps ----------

  /** Signs [app] in to the server, turned on if it was off. Null: there is no server yet. */
  suspend fun connectionFor(app: String): Connection? {
    if (!account.isSignedIn) return null
    val info = try {
      serverInfo(account.servers.serverUrl, account, engine)
    } catch (e: ApiException) {
      if (e.status == 404) throw SetupException(TOO_OLD)
      throw e
    }
    val there = info.apps[app] ?: throw SetupException(TOO_OLD)
    if (!there.on) withApi(info) { turn(app, true) }
    return Connection(
      authUrl = account.servers.authUrl,
      serverUrl = there.address,
      code = account.codeFor(app),
      access = CloudAccess(cloudflare.account?.name, _state.value.known.hasPassword),
    )
  }

  /** For the app that talks: the live model as it is chosen on the server. */
  suspend fun liveAccess(refused: String?): LiveAccess {
    if (!account.isSignedIn) throw NoLiveModelException(null)
    return try {
      withApi(_state.value.info ?: serverInfo(account.servers.serverUrl, account, engine)) { liveAccess(refused) }
    } catch (e: ApiException) {
      throw when (e.status) {
        404 -> SetupException(TOO_OLD)
        409 -> NoLiveModelException(e.message)
        else -> e
      }
    }
  }

  // ---------- The rest ----------

  fun setUpdatesItself(on: Boolean) = keep(_state.value.known.copy(updatesItself = on))

  /** The person signed out. The server stays, and isn't signed in to again until they want it. */
  fun forget() {
    store.write(KEY, null, KnownServer.serializer())
    store.write(LEFT, KnownServer(), KnownServer.serializer())
    _state.value = ServerState()
  }

  fun dismiss() = _state.update { it.copy(error = null) }

  private fun setup() = cloudflare.account?.let { ServerSetup(CloudflareApi(cloudflare::token, engine), it.id, ask = ::ask) }

  private suspend fun ask(address: String): Answer {
    val response = api.get("$address/info")
    return if (response.status.isSuccess()) Answer.Version(CocoJson.decodeFromString(ServerInfo.serializer(), response.body<String>()).server) else Answer.Failed(response.status.value)
  }

  private suspend fun <T> withApi(info: ServerInfo? = _state.value.info, block: suspend ServerApi.() -> T): T {
    val address = info?.cloud ?: throw SetupException("Your server doesn't answer. Try again.")
    return ServerApi(address, account, engine).use { it.block() }
  }

  private fun keep(known: KnownServer) {
    store.write(KEY, known, KnownServer.serializer())
    _state.update { it.copy(known = known) }
  }

  private fun say(step: String?) = _state.update { it.copy(step = step) }

  private fun run(first: String, block: suspend () -> Unit) = act({ it.copy(step = first) }, { it.copy(step = null) }, block)

  private fun save(block: suspend () -> Unit) = act({ it.copy(saving = true) }, { it.copy(saving = false) }, block)

  private fun act(begin: (ServerState) -> ServerState, end: (ServerState) -> ServerState, block: suspend () -> Unit) {
    if (_state.value.busy) return
    _state.update { begin(it).copy(error = null) }
    scope.launch {
      try {
        turn.withLock { block() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Not done", e)
        _state.update { it.copy(error = describe(e)) }
      }
    }.also { job -> job.invokeOnCompletion { _state.update(end) } } // also when given up before it began
  }

  /** Nobody asked for it, so nobody is told when it doesn't work: the next time does it. */
  private suspend fun quietly(block: suspend () -> Unit) {
    try {
      block()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("CocoCloud", "Couldn't look after the server", e)
    }
  }

  /** Whatever is being done is done. */
  suspend fun settled() = _state.first { !it.busy }

  internal companion object {
    private const val KEY = "server"
    private const val LEFT = "left"
    private const val TOO_OLD = "Your server is too old for this. Update it in Coco Cloud, under Server."
    private const val SEEN_TRIES = 10
    private const val SEEN_PAUSE_MS = 2_000L

    fun describe(e: Exception): String = when {
      e is SetupException -> e.message!!
      e is NotSignedInException -> "Sign in with Cloudflare first."
      e is CloudflareException && (e.status == 401 || e.code == 10000) -> "Cloudflare says Coco Cloud may not do this. Sign in to Cloudflare again and allow everything it asks for."
      e is CloudflareException -> "Cloudflare refused: ${e.message}"
      e is IOException -> "No connection. Nothing is lost: try again and it goes on where it stopped."
      else -> e.message ?: e.toString()
    }
  }
}

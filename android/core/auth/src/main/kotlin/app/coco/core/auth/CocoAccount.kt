package app.coco.core.auth

import app.coco.core.network.ApiException
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AccountState {
  /**
   * Nobody is signed in: nobody ever was, or the person signed out. When the server ended the session instead (revoked or
   * expired), [ended] says whose it was and why, also after a restart: their data on this phone is not to be deleted,
   * least of all what wasn't sent yet.
   */
  data class SignedOut(val ended: EndedSession? = null) : AccountState
  data class SignedIn(val user: AuthUser) : AccountState
}

/** Result of the first sign-in step. */
sealed interface SignInStep {
  data class Done(val user: AuthUser) : SignInStep
  /** Two-step verification is on: ask for a code ([methods]: "totp", "recovery") and call [CocoAccount.completeSignIn]. */
  data class NeedsCode(val mfaToken: String, val methods: List<String>) : SignInStep
}

/**
 * The signed-in Coco account of this app: sign-in (with the second step when required), sign-out, and the access token
 * every product API client sends (it implements [BearerTokenProvider]; pass it as `auth` to CocoHttp.client).
 *
 * Tokens are refreshed shortly before they expire and when a server answers 401. Refreshes are serialized with one
 * [Mutex] for the whole process (UI, WorkManager and the push service share the instance), so concurrent 401s cause one
 * refresh. `409 refresh_superseded` (a parallel refresh won) re-reads the store; `invalid_grant` (session revoked or
 * expired) signs out.
 */
class CocoAccount(
  private val store: SecureTokenStore,
  /** "mail", "messenger", …: the app the session is opened for. */
  val app: String,
  /** Shown in the user's session list, e.g. "Pixel 9 (Coco Mail)". */
  private val clientName: String,
  /** Debug builds may use http://10.0.2.2 or http://localhost. */
  val allowLocalHttp: Boolean = false,
  engine: HttpClientEngine = OkHttp.create(),
  private val clock: () -> Long = System::currentTimeMillis,
  /** Refresh this long before the access token expires. */
  private val refreshMarginMs: Long = 60_000,
) : BearerTokenProvider {
  private val refreshLock = Mutex()
  private val refreshing = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val _state = MutableStateFlow<AccountState>(
    store.session?.let { AccountState.SignedIn(it.user) } ?: AccountState.SignedOut(store.ended),
  )
  val state: StateFlow<AccountState> = _state.asStateFlow()

  val api = AuthApi(CocoHttp.client({ store.servers.authUrl }, engine, auth = this, requestTimeoutMs = 30_000))

  val isSignedIn: Boolean get() = store.session != null
  val user: AuthUser? get() = store.session?.user
  val sessionId: String? get() = store.session?.sessionId

  /** The servers the build comes with; not complete in a build without any. */
  val defaultServers: ServerUrls get() = store.defaults

  /** Coco Auth and product server URLs (validated with [ServerUrlRule]; see [ServerCheck] for ones someone typed in). */
  var servers: ServerUrls
    get() = store.servers
    set(value) {
      val auth = ServerUrlRule.check(value.authUrl, allowLocalHttp).getOrThrow()
      val server = ServerUrlRule.check(value.serverUrl, allowLocalHttp).getOrThrow()
      store.servers = ServerUrls(auth, server)
    }

  // ---------- Signing in and out ----------

  suspend fun signIn(username: String, password: String): SignInStep {
    val res = api.login(LoginRequest(username.trim(), password, app, ClientInfo("android", clientName)))
    if (res.mfaRequired) {
      return SignInStep.NeedsCode(res.mfaToken ?: error("Server asked for a code without a challenge"), res.methods)
    }
    return SignInStep.Done(save(res.tokens() ?: error("Server sent no tokens")))
  }

  /** Second step: a 6-digit code from the authenticator app, or a recovery code. */
  suspend fun completeSignIn(mfaToken: String, code: String): AuthUser =
    save(api.loginMfa(MfaRequest(mfaToken, code.filterNot { it.isWhitespace() })))

  /** Signs in with a code another Coco app on this phone got for this one ([PhoneSignIn.code]). */
  suspend fun signInWithCode(code: String): AuthUser =
    save(api.loginAppCode(AppCodeLogin(code, app, ClientInfo("android", clientName))))

  /** Takes over a session that was made for this app on the person's own server (core:cloud); [refreshToken] is its first. */
  suspend fun signInWithSession(refreshToken: String): AuthUser {
    val tokens = api.refresh(refreshToken)
    return save(tokens.copy(user = api.me(tokens.accessToken).user))
  }

  /** A one-time code that signs this account in to [otherApp] on this phone. */
  suspend fun codeFor(otherApp: String): String = refreshLock.withLock { // no refresh may swap the token meanwhile
    val current = store.session ?: throw ApiException(401, "invalid_grant", "Not signed in")
    try {
      api.appCode(AppCodeRequest(current.refreshToken, otherApp)).code
    } catch (e: ApiException) {
      if (e.code == "invalid_grant") wipe("You were signed out. Sign in again.")
      throw e
    }
  }

  private fun save(t: TokenResponse): AuthUser {
    val user = t.user ?: error("Server sent no user")
    store.session = StoredSession(t.accessToken, t.refreshToken, clock() + t.expiresIn * 1000, t.session?.id, user)
    _state.value = AccountState.SignedIn(user)
    return user
  }

  /** Ends the session on the server (best effort, a few seconds at most), then forgets the tokens. */
  suspend fun signOut() {
    if (store.session != null) {
      withTimeoutOrNull(5_000) { runCatching { api.logout() } }
    }
    wipe(null)
  }

  /** [reason]: why the server ended the session; null when the person signed out. */
  private fun wipe(reason: String?) {
    val ended = store.session?.user?.takeIf { reason != null }?.let { EndedSession(it, reason!!) }
    store.clearSession(ended)
    _state.value = AccountState.SignedOut(ended)
  }

  /** Re-reads the user from the server (e.g. after the account changed elsewhere). */
  suspend fun refreshUser(): AuthUser {
    val me = api.me()
    store.session?.let { store.session = it.copy(user = me.user) }
    _state.value = AccountState.SignedIn(me.user)
    return me.user
  }

  // ---------- Tokens ----------

  override suspend fun accessToken(): String? {
    val s = store.session ?: return null
    if (s.expiresAt - clock() > refreshMarginMs) return s.accessToken
    return try {
      refresh(stale = s.accessToken, force = false)
    } catch (e: Exception) {
      // Couldn't refresh (offline, server trouble): the old token may still be good for a little while.
      if (s.expiresAt > clock()) s.accessToken else throw e
    }
  }

  override suspend fun refreshAfterRejected(rejected: String): String? = refresh(stale = rejected, force = true)

  /**
   * Refreshes unless someone else already replaced [stale]. One at a time across the process. Returns the token to use,
   * or null when signed out. Whoever asked may go away meanwhile (a screen is left): it is finished all the same, because
   * the server has replaced the refresh token by then, and a new one that isn't kept ends the session.
   */
  private suspend fun refresh(stale: String, force: Boolean): String? = refreshing.async { refreshNow(stale, force) }.await()

  private suspend fun refreshNow(stale: String, force: Boolean): String? = refreshLock.withLock {
    var current = store.session ?: return null
    if (current.accessToken != stale && (force || current.expiresAt - clock() > refreshMarginMs)) {
      return current.accessToken // refreshed while this one waited for the lock
    }
    var attempt = 0
    while (true) {
      try {
        val t = api.refresh(current.refreshToken)
        // Signed out, or in again, while it was under way: that counts.
        if (store.session?.refreshToken != current.refreshToken) return store.session?.accessToken
        val updated = current.copy(
          accessToken = t.accessToken,
          refreshToken = t.refreshToken,
          expiresAt = clock() + t.expiresIn * 1000,
          sessionId = t.session?.id ?: current.sessionId,
          user = t.user ?: current.user,
        )
        store.session = updated
        return updated.accessToken
      } catch (e: ApiException) {
        when {
          e.code == "invalid_grant" || e.status == 401 -> {
            if (store.session?.refreshToken != current.refreshToken) return store.session?.accessToken
            wipe("You were signed out. Sign in again.")
            return null
          }
          e.code == "refresh_superseded" || e.status == 409 -> {
            // Another refresh with the same token won: its result is (or soon will be) in the store.
            val reread = store.reload() ?: run { _state.value = AccountState.SignedOut(); return null }
            if (reread.refreshToken != current.refreshToken) return reread.accessToken
            if (++attempt >= MAX_SUPERSEDED_RETRIES) throw e
            delay(250L * attempt)
            current = reread
          }
          else -> throw e
        }
      }
    }
    @Suppress("UNREACHABLE_CODE") null
  }

  private companion object {
    const val MAX_SUPERSEDED_RETRIES = 3
  }
}

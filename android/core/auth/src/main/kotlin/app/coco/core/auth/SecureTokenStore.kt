package app.coco.core.auth

import app.coco.core.common.KeyValueStore
import kotlinx.serialization.Serializable

/** What a signed-in app keeps: the token pair, when the access token expires, the session and the user. */
@Serializable
data class StoredSession(
  val accessToken: String,
  val refreshToken: String,
  /** Epoch ms when [accessToken] expires. */
  val expiresAt: Long,
  val sessionId: String? = null,
  val user: AuthUser,
)

/** A session the server ended ([reason] is a sentence): whose it was, so that what this phone keeps for them is still theirs. */
@Serializable
data class EndedSession(val user: AuthUser, val reason: String)

/**
 * Where the app signs in (Coco Auth) and which product server it talks to. Changeable on the sign-in screen; empty in a
 * build without servers of its own, until the person entered theirs.
 */
@Serializable
data class ServerUrls(val authUrl: String, val serverUrl: String) {
  val isComplete get() = authUrl.isNotEmpty() && serverUrl.isNotEmpty()
}

/**
 * Tokens, user, session id and server URLs, encrypted with [cipher] (AES-256-GCM, key in the Android Keystore) and kept
 * in [kv] (a SharedPreferences file excluded from cloud backup and device transfer). A blob that can't be decrypted
 * (e.g. restored onto another phone) counts as signed out.
 */
class SecureTokenStore(
  kv: KeyValueStore,
  cipher: TokenCipher,
  val defaults: ServerUrls,
) {
  private val sealed = SealedStore(kv, cipher)

  @Volatile private var cachedSession: StoredSession? = null
  @Volatile private var sessionLoaded = false
  @Volatile private var cachedServers: ServerUrls? = null

  @get:Synchronized @set:Synchronized
  var session: StoredSession?
    get() {
      if (!sessionLoaded) {
        cachedSession = sealed.read(KEY_SESSION, StoredSession.serializer())
        sessionLoaded = true
        if (cachedSession != null) keepServers()
      }
      return cachedSession
    }
    set(value) {
      sealed.write(KEY_SESSION, value, StoredSession.serializer())
      cachedSession = value
      sessionLoaded = true
      if (value != null) {
        ended = null
        keepServers()
      }
    }

  /** Set while the last session is one the server ended; signing in or out clears it. */
  @get:Synchronized @set:Synchronized
  var ended: EndedSession?
    get() = sealed.read(KEY_ENDED, EndedSession.serializer())
    set(value) = sealed.write(KEY_ENDED, value, EndedSession.serializer())

  /** A session belongs to the servers it was opened at, whatever [defaults] a later version of the app comes with. */
  private fun keepServers() {
    if (KEY_SERVERS !in sealed && servers.isComplete) servers = servers
  }

  /** Reads the session from storage again (another refresh may have stored a newer pair). */
  @Synchronized
  fun reload(): StoredSession? {
    sessionLoaded = false
    return session
  }

  @get:Synchronized @set:Synchronized
  var servers: ServerUrls
    get() = cachedServers ?: (sealed.read(KEY_SERVERS, ServerUrls.serializer()) ?: defaults).also { cachedServers = it }
    set(value) {
      sealed.write(KEY_SERVERS, value, ServerUrls.serializer())
      cachedServers = value
    }

  @Synchronized
  fun clearSession(ended: EndedSession? = null) {
    session = null
    this.ended = ended
  }

  companion object {
    /** The SharedPreferences file name; the backup rules exclude it. */
    const val PREFS_FILE = "coco_auth"
    private const val KEY_SESSION = "session"
    private const val KEY_ENDED = "ended"
    private const val KEY_SERVERS = "servers"
  }
}

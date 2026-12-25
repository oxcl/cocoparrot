package app.coco.core.push

import app.coco.core.common.KeyValueStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the server knows about reaching this phone, kept across starts: the registration it last accepted and the
 * transports it can deliver ([can] is null until it said so).
 */
@Serializable
data class ServerPush(val has: PushRegistration? = null, val can: List<String>? = null)

/**
 * Keeps a product backend told how to reach this phone: [sync] sends the current registration when it changed since it
 * was last accepted, or always when forced. [current] asks the chosen transport ([CocoPush.registration]).
 */
class PushRegistrar(
  private val kv: KeyValueStore,
  private val current: suspend () -> PushRegistration?,
) {
  private val lock = Mutex()
  private val _server = MutableStateFlow(
    kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<ServerPush>(it) }.getOrNull() } ?: ServerPush(),
  )
  val server: StateFlow<ServerPush> = _server.asStateFlow()

  /**
   * True if the server has the current registration, false if there is nothing to send (push off, no token) or the server
   * can't deliver that transport. [register] answers what the server can deliver, or null if it doesn't say; when it
   * throws, the server is still taken to have the old registration, so the next sync tries again.
   */
  suspend fun sync(force: Boolean = false, register: suspend (PushRegistration) -> List<String>?): Boolean = lock.withLock {
    val now = current() ?: return false
    if (!force && now == _server.value.has) return true
    try {
      accepted(now, register(now))
      true
    } catch (e: ApiException) {
      refused(unsupported(e) ?: throw e)
      false
    }
  }

  /** The server took [registration] (null: it registered the phone without one). */
  fun accepted(registration: PushRegistration?, can: List<String>?) =
    save(ServerPush(registration ?: _server.value.has, can ?: _server.value.can))

  /** The server can't deliver what it was asked for: it keeps what it had. */
  fun refused(can: List<String>) = save(_server.value.copy(can = can))

  /** Signed out, or the server dropped this phone. */
  fun forget() = save(ServerPush())

  private fun save(value: ServerPush) {
    if (value == ServerPush()) kv.remove(KEY) else kv.putString(KEY, CocoJson.encodeToString(ServerPush.serializer(), value))
    _server.value = value
  }

  companion object {
    const val KEY = "pushServer"

    /** What the server can deliver, if [e] is its "409 push_unsupported"; null for any other error. */
    fun unsupported(e: ApiException): List<String>? =
      if (e.code != "push_unsupported") null
      else runCatching { e.details!!["pushTransports"]!!.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
  }
}

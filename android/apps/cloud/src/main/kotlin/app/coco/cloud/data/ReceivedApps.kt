package app.coco.cloud.data

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import app.coco.core.push.UnifiedPush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException

/**
 * An app on this phone that asked to be received for. [token] is its own secret for that, [address] the id of its address on
 * the server; null while it waits for one (nobody signed in, no connection).
 */
@Serializable
data class ReceivedApp(val token: String, val packageName: String, val address: String? = null)

/** How the apps are told; Android's broadcasts on a phone. */
interface AppMessenger {
  fun isInstalled(packageName: String): Boolean
  fun endpoint(app: ReceivedApp, url: String)
  fun failed(packageName: String, token: String, reason: String)
  fun unregistered(app: ReceivedApp)
  fun message(app: ReceivedApp, bytes: ByteArray)
}

/**
 * The apps this phone receives for, and their addresses. An app that asked before the person signed in, or while there was
 * no connection, isn't forgotten: it hears its address as soon as there is one. The same after a new sign-in, which gives all of them new ones.
 */
class ReceivedApps(
  private val kv: KeyValueStore,
  private val api: () -> PushApi,
  private val serverUrl: () -> String,
  private val signedIn: () -> Boolean,
  private val tell: AppMessenger,
  /** Something went wrong with the server: register this phone again, which ends in [reconcile]. */
  private val repair: () -> Unit,
) {
  private val lock = Mutex()
  private val _apps = MutableStateFlow(
    kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString(LIST, it) }.getOrNull() }.orEmpty(),
  )
  val apps: StateFlow<List<ReceivedApp>> = _apps.asStateFlow()

  suspend fun register(packageName: String, token: String) = lock.withLock {
    val known = _apps.value.firstOrNull { it.token == token }
    if (known != null && known.packageName != packageName) return@withLock tell.failed(packageName, token, UnifiedPush.INTERNAL_ERROR)
    if (known == null) {
      if (_apps.value.count { it.packageName == packageName } >= MAX_PER_APP) return@withLock tell.failed(packageName, token, UnifiedPush.ACTION_REQUIRED)
      // An app without an address yet asks with a new token each time: only its last one still means something.
      save(_apps.value.filterNot { it.packageName == packageName && it.address == null } + ReceivedApp(token, packageName))
    }
    val app = known ?: _apps.value.last()
    if (app.address != null) return@withLock tell.endpoint(app, url(app.address))
    if (!signedIn()) return@withLock tell.failed(packageName, token, UnifiedPush.ACTION_REQUIRED)
    try {
      address(app)
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      tell.failed(packageName, token, UnifiedPush.NETWORK)
      repair()
    } catch (e: Exception) {
      tell.failed(packageName, token, UnifiedPush.INTERNAL_ERROR)
      repair()
    }
  }

  suspend fun unregister(packageName: String, token: String) = lock.withLock {
    val app = _apps.value.firstOrNull { it.token == token && it.packageName == packageName } ?: return@withLock
    remove(app)
    tell.unregistered(app)
  }

  /** The server has [addresses] for this phone. What it lost is asked for again, what no app has is given back. */
  suspend fun reconcile(addresses: List<String>) = lock.withLock {
    _apps.value.filterNot { tell.isInstalled(it.packageName) }.forEach { remove(it) }
    save(_apps.value.map { if (it.address in addresses) it else it.copy(address = null) })
    _apps.value.filter { it.address == null }.forEach { address(it) }
    (addresses - _apps.value.mapNotNull { it.address }.toSet()).forEach { api().removeAddress(it) }
  }

  /** Nobody is signed in any more: the addresses are dead, but the apps still want new ones. */
  suspend fun signedOut() = lock.withLock { save(_apps.value.map { it.copy(address = null) }) }

  /** A message for the app with [address]; false when there is no such app. */
  suspend fun message(address: String, bytes: ByteArray): Boolean {
    val app = _apps.value.firstOrNull { it.address == address } ?: return false
    if (tell.isInstalled(app.packageName)) tell.message(app, bytes) else lock.withLock { remove(app) }
    return true
  }

  private suspend fun address(app: ReceivedApp) {
    val address = api().addAddress()
    val now = app.copy(address = address)
    save(_apps.value.map { if (it.token == app.token) now else it })
    tell.endpoint(now, url(address))
  }

  /** The server may be out of reach; [reconcile] gives back what is left there. */
  private suspend fun remove(app: ReceivedApp) {
    save(_apps.value - app)
    if (app.address != null && signedIn()) runCatching { api().removeAddress(app.address) }.onFailure { if (it is CancellationException) throw it }
  }

  private fun url(address: String) = "${serverUrl().trimEnd('/')}/p/$address"

  private fun save(apps: List<ReceivedApp>) {
    if (apps == _apps.value) return
    kv.edit(commit = true) { putString(KEY, CocoJson.encodeToString(LIST, apps)) }
    _apps.value = apps
  }

  private companion object {
    const val KEY = "apps"
    /** An app has one per account. More would be a mistake, or an attempt to fill this up. */
    const val MAX_PER_APP = 50
    val LIST = ListSerializer(ReceivedApp.serializer())
  }
}

package app.coco.core.push

import android.content.Context
import android.util.Log
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.items.CocoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What an app does with push (docs/SHARED.md §5), called on a background thread: a new item (usually
 * [CocoNotifier.show] after the app's own checks), a sync signal, a notice, and a registration to send.
 */
interface PushHandler {
  fun onItem(context: Context, item: CocoItem)
  fun onSync(context: Context, app: String) {}
  fun onNotice(context: Context, app: String, notice: String, message: String) = CocoNotifier.notice(context, app, notice, message)

  /** A message of the app's own kind (Coco Push hands on other apps' messages). False: not known. */
  fun onOther(context: Context, message: PushMessage.Other): Boolean = false

  /** How this phone is reached changed (another choice, a new token): send [CocoPush.registrar]'s registration to the server. */
  fun onRegistrationChanged(context: Context)

  /** The server ended this phone's registration (signed out, removed or disabled elsewhere). */
  fun onDropped(context: Context) {}
}

/** One [transport] as offered to the person; [availability] also says when the server is the one that can't do it. */
data class PushOption(val transport: PushTransport, val availability: PushAvailability) {
  val isAvailable get() = availability is PushAvailability.Available
}

/**
 * Push for every Coco app, whatever carries it. The app gives its own transports to [init]; those of modules in the
 * build are found ([PushTransport.discover]). With more than one, the person chooses ([choose], the shared
 * NotificationSetupScreen); an app with a single transport just uses it.
 *
 * A transport listens while the server uses it: a new choice first gets registered with the server, and only then does
 * the old one stop, so nothing is missed in between (or while offline).
 */
object CocoPush {
  private const val TAG = "CocoPush"
  private const val KEY_CHOICE = "choice"
  private const val KEY_ASKED = "asked:"

  @Volatile private var handler: PushHandler? = null
  @Volatile private var safeMode = false
  private lateinit var kv: KeyValueStore
  private lateinit var app: Context
  private val running = mutableSetOf<String>()

  var transports: List<PushTransport> = emptyList()
    private set

  /** What the server was told, and what it can do. */
  lateinit var registrar: PushRegistrar
    private set

  private val _choice = MutableStateFlow<String?>(null)

  /** The id of the chosen transport; null until the person chose (never null with a single transport). */
  val choice: StateFlow<String?> = _choice.asStateFlow()

  /** The chosen transport. */
  val current: PushTransport? get() = transport(_choice.value)

  fun transport(id: String?): PushTransport? = transports.firstOrNull { it.id == id }

  /** Call in Application.onCreate. [own] are the transports the app sets up itself. */
  fun init(
    context: Context,
    handler: PushHandler,
    own: List<PushTransport> = emptyList(),
    safeMode: Boolean = false,
    kv: KeyValueStore = SharedPreferencesStore(context, "coco_push"),
    found: List<PushTransport> = PushTransport.discover(),
  ) {
    app = context.applicationContext ?: context
    this.handler = handler
    this.safeMode = safeMode
    this.kv = kv
    running.clear()
    transports = (found + own).sortedByDescending { it.rank }
    registrar = PushRegistrar(kv, ::registration)
    _choice.value = transports.singleOrNull()?.id ?: kv.getString(KEY_CHOICE)?.takeIf { transport(it) != null }
    start(app)
  }

  // ---------- Choosing ----------

  /** What the person can choose from, best first. */
  fun options(context: Context): List<PushOption> {
    val can = registrar.server.value.can
    return transports.map { t ->
      val here = t.availability(context)
      PushOption(
        t,
        if (here is PushAvailability.Available && !t.withoutServer && can != null && t.id !in can) {
          PushAvailability.Unavailable("Your server isn't set up for this.")
        } else here,
      )
    }
  }

  /** The person's choice: kept, and sent to the server by the app. */
  fun choose(context: Context, id: String) {
    val transport = requireNotNull(transport(id)) { "Unknown push transport $id" }
    if (_choice.value == id) return
    kv.putString(KEY_CHOICE, id)
    _choice.value = id
    Log.i(TAG, "Notifications: ${transport.title}")
    handler?.onRegistrationChanged(context.applicationContext ?: context)
  }

  /** What the chosen transport still wants the person to allow; once per transport with [onlyOnce]. */
  fun request(context: Context, onlyOnce: Boolean = false): PushRequest? {
    val t = current ?: return null
    if (onlyOnce && kv.getBoolean(KEY_ASKED + t.id) == true) return null
    return t.request(context)
  }

  fun asked() = current?.let { kv.putBoolean(KEY_ASKED + it.id, true) }

  // ---------- Registering ----------

  /** How the server can reach this phone now, by the chosen transport. */
  suspend fun registration(): PushRegistration? = current?.takeUnless { paused(it) }?.registration(app)

  suspend fun token(): String? = registration()?.token

  /** Sends the current registration to the server with [register] (see [PushRegistrar.sync]) and listens accordingly. */
  suspend fun sync(context: Context, force: Boolean = false, register: suspend (PushRegistration) -> List<String>?): Boolean =
    registrar.sync(force, register).also { start(context) }

  /** The server took [registration] along with this phone (null: it took the phone without one) and can deliver [can]. */
  fun registered(context: Context, registration: PushRegistration?, can: List<String>) {
    registrar.accepted(registration, can)
    start(context)
  }

  /** For transports: this phone's address with [transport] changed, or the server doesn't know it any more. */
  fun registrationChanged(context: Context, transport: String) {
    if (_choice.value == transport) handler?.onRegistrationChanged(context)
  }

  /**
   * For transports: the server ended this phone's registration with [transport]. Nothing listens until it registers
   * again. After a change the server says the same to the old transport, possibly before its answer to the change
   * arrives: the person has left that one, so it is not a drop.
   */
  @Synchronized
  fun dropped(context: Context, transport: String) {
    if (registrar.server.value.has?.transport != transport || _choice.value != transport) return
    signedOut(context)
    handler?.onDropped(context)
  }

  // ---------- Listening ----------

  /**
   * Listens on the transport the server uses and stops any other. Called by [init] and [sync]; call it again when the app
   * is opened (Android may have refused to start it in the background).
   */
  @Synchronized
  fun start(context: Context) {
    val wanted = transports.singleOrNull()?.id ?: registrar.server.value.has?.transport
    for (t in transports) {
      if (t.id != wanted) {
        if (running.remove(t.id)) t.stop(context)
      } else if (!paused(t)) {
        running += t.id
        t.start(context)
      }
    }
  }

  /** The account is gone from this phone: the choice stays, everything else ends. */
  @Synchronized
  fun signedOut(context: Context) {
    registrar.forget()
    if (transports.size > 1) start(context)
  }

  private fun paused(t: PushTransport) = safeMode && t.skippedAfterCrash

  // ---------- Messages ----------

  /** Reads a message and hands it to the app's handler; false if it was dropped (no handler yet, unreadable). */
  fun dispatch(context: Context, data: Map<String, String>): Boolean {
    val h = handler ?: return false.also { Log.w(TAG, "Push before the app set a handler") }
    when (val m = PushPayload.parse(data)) {
      is PushMessage.Item -> h.onItem(context, m.item)
      is PushMessage.Sync -> h.onSync(context, m.app)
      is PushMessage.Notice -> h.onNotice(context, m.app, m.notice, m.message)
      is PushMessage.Other -> if (!h.onOther(context, m)) return false.also { Log.w(TAG, "Unknown push kind ${m.kind}") }
      null -> return false.also { Log.w(TAG, "Unreadable push: ${data.keys}") }
    }
    return true
  }

  /** One line for the settings of an app without a choice. */
  fun statusText(what: String = "Push notifications"): String {
    val t = current ?: return "$what: off"
    val here = t.availability(app)
    return when {
      here is PushAvailability.Unavailable -> "$what: off (${here.reason.trimEnd('.')})"
      paused(t) -> "$what: paused after a crash; reopen the app later"
      else -> "$what: on"
    }
  }
}

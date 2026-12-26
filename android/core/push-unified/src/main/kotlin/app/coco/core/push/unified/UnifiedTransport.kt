package app.coco.core.push.unified

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoPush
import app.coco.core.push.PushAvailability
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushStatus
import app.coco.core.push.PushTransport
import app.coco.core.push.UnifiedPush
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/** What this app agreed on with the app that receives for it, the [distributor]. */
@Serializable
internal data class Agreement(val distributor: String, val token: String, val keys: WebPushKeys, val endpoint: String? = null)

/**
 * Another app on the phone receives for all apps (UnifiedPush): Coco Push, or one like ntfy. Messages are sealed for this app,
 * so neither that app nor its server can read them.
 */
class UnifiedTransport internal constructor(private val store: (Context) -> KeyValueStore) : PushTransport {
  constructor() : this({ SharedPreferencesStore(it, "coco_push_unified") })

  override val id = "unified"
  override val title = "Coco Push"
  override val summary = "The app Coco Push receives for all your Coco apps: one connection and one permanent notification, or none with your own Firebase."
  override val rank = 110
  override val status = MutableStateFlow(OFF)

  override fun availability(context: Context): PushAvailability =
    if (UnifiedPush.distributors(context).isNotEmpty()) PushAvailability.Available
    else PushAvailability.Unavailable("It isn't on this phone yet.", "Get Coco Push" to Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD)))

  /** Null until the distributor gave an address; it is told to the server when it arrives ([received]). */
  override suspend fun registration(context: Context): PushRegistration? {
    val a = agreement(context)
    if (a?.endpoint == null || a.distributor !in UnifiedPush.distributors(context)) {
      register(context)
      return null
    }
    return PushRegistration(id, json.encodeToString(Address.serializer(), Address(a.endpoint, a.keys.public, a.keys.auth)))
  }

  /** Asking again at every start is how both sides notice that one of them forgot the other. */
  override fun start(context: Context) = register(context)

  override fun stop(context: Context) {
    agreement(context)?.let { a -> UnifiedPush.ask(context, a.distributor, UnifiedPush.UNREGISTER) { putExtra(UnifiedPush.TOKEN, a.token) } }
    keep(context, null)
    status.value = OFF
  }

  @Synchronized
  private fun register(context: Context) {
    val installed = UnifiedPush.distributors(context)
    var a = agreement(context)?.takeIf { it.distributor in installed }
    val distributor = a?.distributor ?: choose(context, installed)
    if (distributor == null) {
      keep(context, null)
      status.value = PushStatus("Coco Push isn't on this phone any more, so nothing arrives.", ok = false)
      return
    }
    // A token that was refused isn't used again: until there is an address, each try has its own.
    if (a?.endpoint == null) a = Agreement(distributor, UUID.randomUUID().toString(), a?.keys ?: WebPushKeys.make()).also { keep(context, it) }
    status.value = if (a.endpoint == null) PushStatus("Asking Coco Push", ok = false) else ON
    UnifiedPush.ask(context, distributor, UnifiedPush.REGISTER) {
      putExtra(UnifiedPush.TOKEN, a.token)
      putExtra(UnifiedPush.PURPOSE, context.applicationInfo.loadLabel(context.packageManager).toString())
    }
  }

  /** Ours if it is there, else the one the person made the phone's default, else any. */
  private fun choose(context: Context, installed: List<String>): String? {
    if (OURS in installed) return OURS
    val link = Intent(Intent.ACTION_VIEW, Uri.parse("unifiedpush://link"))
    val default = context.packageManager.resolveActivity(link, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    return default?.takeIf { it in installed } ?: installed.firstOrNull()
  }

  /** What the distributor says. Off the main thread. */
  internal fun received(context: Context, intent: Intent) {
    val a = agreement(context)
    if (a == null || intent.getStringExtra(UnifiedPush.TOKEN) != a.token) return
    when (intent.action) {
      UnifiedPush.NEW_ENDPOINT -> {
        val endpoint = intent.getStringExtra(UnifiedPush.ENDPOINT) ?: return
        status.value = ON
        if (endpoint != a.endpoint) {
          keep(context, a.copy(endpoint = endpoint))
          CocoPush.registrationChanged(context, id)
        }
      }
      UnifiedPush.MESSAGE -> try {
        CocoPush.dispatch(context, a.keys.open(intent.getByteArrayExtra(UnifiedPush.BYTES) ?: return))
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't handle a message", e)
      }
      // The address is dead. The next start asks for a new one.
      UnifiedPush.UNREGISTERED -> {
        keep(context, a.copy(endpoint = null))
        status.value = PushStatus("Coco Push stopped receiving for this app. Open it to see why.", ok = false)
      }
      UnifiedPush.REGISTRATION_FAILED -> if (a.endpoint == null) status.value = PushStatus(
        when (intent.getStringExtra(UnifiedPush.REASON)) {
          UnifiedPush.ACTION_REQUIRED -> "Coco Push isn't set up yet. Open it."
          UnifiedPush.NETWORK -> "Waiting for network"
          UnifiedPush.VAPID_REQUIRED -> "The app that receives on this phone wants something this app doesn't have. Install Coco Push."
          else -> "Coco Push couldn't take this app. It is asked again when the app starts."
        },
        ok = false,
      )
    }
    val message = intent.getStringExtra(UnifiedPush.ID) ?: return
    UnifiedPush.ask(context, a.distributor, UnifiedPush.MESSAGE_ACK) {
      putExtra(UnifiedPush.TOKEN, a.token)
      putExtra(UnifiedPush.ID, message)
    }
  }

  internal fun agreement(context: Context): Agreement? =
    store(context).getString(KEY)?.let { runCatching { json.decodeFromString(Agreement.serializer(), it) }.getOrNull() }

  private fun keep(context: Context, a: Agreement?) =
    store(context).edit(commit = true) { putString(KEY, a?.let { json.encodeToString(Agreement.serializer(), it) }) }

  /** What the server is told (packages/push/src/webpush.ts). */
  @Serializable private data class Address(val endpoint: String, val p256dh: String, val auth: String)

  private companion object {
    const val TAG = "UnifiedTransport"
    const val KEY = "agreement"
    const val OURS = "com.cocoparrot.push"
    const val DOWNLOAD = "https://github.com/oxcl/cocoparrot/releases/download/push/coco-push.apk"
    val json = Json { ignoreUnknownKeys = true }
    val OFF = PushStatus("Off", ok = false)
    val ON = PushStatus("On")
  }
}

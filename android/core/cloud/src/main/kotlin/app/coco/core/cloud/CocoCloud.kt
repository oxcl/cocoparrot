package app.coco.core.cloud

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import app.coco.core.common.CocoApps
import app.coco.core.network.CocoJson
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * Coco Cloud, the central app on this phone, as the others see it (docs/coco/PLAN.md). It alone installs and updates the server, and
 * signs the other apps in to it.
 */
class CocoCloud(private val context: Context) {
  // Its own scope: a call into another app can't be cancelled.
  private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private data class Place(val packageName: String, val authority: String)

  private fun find(): Place? = context.packageManager.queryIntentContentProviders(Intent(ACTION), 0)
    .map { Place(it.providerInfo.packageName, it.providerInfo.authority) }
    .firstOrNull { CocoApps.isOurs(context, it.packageName) }

  /** Whether Coco Cloud is on this phone. */
  fun isHere(): Boolean = find() != null

  /** Signs [app] in, which is turned on if it was off. Null when there is no server yet: Coco Cloud sets it up with the person once it is [open]. */
  suspend fun ask(app: String): Connection? = connection(ASK, app)

  /** The same back from there. Null: they didn't set it up. */
  suspend fun connect(app: String): Connection? = connection(CONNECT, app)

  /** Whose Cloudflare account it is signed in to, as they know it; null when it isn't, or can't say. Asking it lets nobody in. */
  suspend fun name(): String? = try { call(NAME)?.getString(NAME)?.removeSuffix("'s Account")?.takeIf { it.isNotBlank() } } catch (_: IOException) { null }

  /** Whether it is signed in to a server, and so receives notifications for the apps. False too when it can't say. */
  suspend fun receives(): Boolean = try { call(RECEIVES)?.getBoolean(RECEIVES) == true } catch (_: IOException) { false }

  /**
   * What opens a call to the live model that was chosen in Coco Cloud, for now always GPT Live. [refused]: the access OpenAI just didn't take.
   * Throws [NoLiveModelException] when there is none.
   */
  suspend fun live(refused: String? = null): LiveAccess {
    val answer = call(LIVE, refused) ?: throw NoLiveModelException(null)
    answer.getString(NOBODY)?.let { throw NoLiveModelException(it) }
    answer.getString(ERROR)?.let { throw CloudRefusedException(it) }
    return CocoJson.decodeFromString(LiveAccess.serializer(), answer.getString(LIVE) ?: throw NoLiveModelException(null))
  }

  /** [page]: null for where Coco Cloud is, or [APPS], [AI], [LIVE], [SERVER]. */
  fun open(from: Context, page: String? = null) {
    val place = find() ?: return
    context.packageManager.getLaunchIntentForPackage(place.packageName)?.putExtra(PAGE, page)?.let(from::startActivity)
  }

  private suspend fun connection(method: String, app: String): Connection? {
    val answer = call(method, app) ?: return null
    answer.getString(ERROR)?.let { throw CloudRefusedException(it) }
    return answer.getString(CONNECT)?.let { CocoJson.decodeFromString(Connection.serializer(), it) }
  }

  /** Null: Coco Cloud isn't here, or says no. An [IOException]: it couldn't say. Some phones don't let one app start another. */
  private suspend fun call(method: String, arg: String? = null): Bundle? {
    val place = withContext(Dispatchers.IO) { find() } ?: return null
    val answer = withTimeoutOrNull(PATIENCE_MS) {
      calls.async {
        runCatching {
          val client = context.contentResolver.acquireUnstableContentProviderClient(place.authority) ?: throw IOException("Coco Cloud can't be reached")
          client.use { it.call(method, arg, null) }
        }
      }.await()
    } ?: throw IOException("Coco Cloud didn't answer")
    val bundle = answer.getOrElse { Log.w("CocoCloud", "Coco Cloud didn't answer", it); throw IOException("Coco Cloud didn't answer", it) }
    if (bundle?.getBoolean(OFFLINE) == true) throw IOException("Coco Cloud has no connection")
    return bundle
  }

  companion object {
    /** The provider of Coco Cloud, and what it is asked. */
    const val ACTION = "app.coco.action.CLOUD"
    const val ASK = "ask"
    const val CONNECT = "connect"
    const val RECEIVES = "receives"
    const val NAME = "name"

    /** What opens a call to the live model, or [NOBODY] with the reason; also the page where it is chosen. */
    const val LIVE = "live"
    const val NOBODY = "nobody"
    const val OFFLINE = "offline"

    /** Why the server refused, in words for the person. */
    const val ERROR = "error"

    /** Which page to [open]. */
    const val PAGE = "page"
    const val APPS = "apps"
    const val AI = "ai"
    const val SERVER = "server"
    private const val PATIENCE_MS = 20_000L
  }
}

/** A ChatGPT plan, lent until [until] (ms, if it says so): what renews it stays on the person's server (workers/ai, live.ts). */
@Serializable data class LiveAccess(val access: String, val account: String, val until: Long? = null)

/** Nobody does live conversation: it is off, ChatGPT isn't signed in, or there is no Coco Cloud. The message says which, if that is known. */
class NoLiveModelException(message: String?) : Exception(message)

/** The server refused, and why, in a sentence for the person. */
class CloudRefusedException(message: String) : Exception(message)

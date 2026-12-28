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

/**
 * Coco Cloud, the central app on this phone, as the others see it (docs/coco/PLAN.md). It alone is signed in to Cloudflare, and gives
 * an app the person let in what Cloudflare accepts for the next hour or so. What renews that never leaves it.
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

  /** Wants to be let in: the account when it is already, else null, and Coco Cloud asks the person once it is [open]. */
  suspend fun ask(): CloudAccess? = access(ASK)

  /** The account this app may work on, null when it isn't let in. */
  suspend fun access(): CloudAccess? = access(ACCESS)

  /** Whose Cloudflare account it is signed in to, as they know it; null when it isn't, or can't say. Asking it lets nobody in. */
  suspend fun name(): String? = try { call(NAME)?.getString(NAME)?.removeSuffix("'s Account")?.takeIf { it.isNotBlank() } } catch (_: IOException) { null }

  /** Whether it is signed in to a server, and so receives notifications for the apps. False too when it can't say. */
  suspend fun receives(): Boolean = try { call(RECEIVES)?.getBoolean(RECEIVES) == true } catch (_: IOException) { false }

  /** For the next call to Cloudflare. */
  suspend fun token(): String = call(TOKEN)?.getString(TOKEN) ?: throw NotLetInException()

  /** [page]: null for where Coco Cloud is, or [AI]. */
  fun open(from: Context, page: String? = null) {
    val place = find() ?: return
    context.packageManager.getLaunchIntentForPackage(place.packageName)?.putExtra(PAGE, page)?.let(from::startActivity)
  }

  private suspend fun access(method: String) = call(method)?.getString(ACCESS)?.let { CocoJson.decodeFromString(CloudAccess.serializer(), it) }

  /** Null: Coco Cloud isn't here, or says no. An [IOException]: it couldn't say. Some phones don't let one app start another. */
  private suspend fun call(method: String): Bundle? {
    val place = withContext(Dispatchers.IO) { find() } ?: return null
    val answer = withTimeoutOrNull(PATIENCE_MS) {
      calls.async {
        runCatching {
          val client = context.contentResolver.acquireUnstableContentProviderClient(place.authority) ?: throw IOException("Coco Cloud can't be reached")
          client.use { it.call(method, null, null) }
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
    const val ACCESS = "access"
    const val TOKEN = "token"
    const val RECEIVES = "receives"
    const val NAME = "name"
    const val OFFLINE = "offline"

    /** Which page to [open]: the choice of what answers the AI features. */
    const val PAGE = "page"
    const val AI = "ai"
    private const val PATIENCE_MS = 20_000L
  }
}

/** Coco Cloud isn't here, isn't signed in to Cloudflare, or the person took this app's access back. */
class NotLetInException : SetupException("Coco Cloud on this phone doesn't let this app in to Cloudflare. Open it, or turn on Coco Cloud here again.")

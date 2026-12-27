package app.coco.core.cloud

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
 * Coco, the central app on this phone, as the others see it (docs/coco/PLAN.md). It alone is signed in to Cloudflare, and gives
 * an app the person let in what Cloudflare accepts for the next hour or so. What renews that never leaves it.
 */
class CocoHub(private val context: Context) {
  // Its own scope: a call into another app can't be cancelled.
  private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private data class Place(val packageName: String, val authority: String)

  private fun find(): Place? = context.packageManager.queryIntentContentProviders(Intent(ACTION), 0)
    .map { Place(it.providerInfo.packageName, it.providerInfo.authority) }
    .firstOrNull { CocoApps.isOurs(context, it.packageName) }

  /** Whether Coco is on this phone. */
  fun isHere(): Boolean = find() != null

  /** Wants to be let in: the account when it is already, else null, and Coco asks the person once it is [open]. */
  suspend fun ask(): CloudAccess? = access(ASK)

  /** The account this app may work on, null when it isn't let in. */
  suspend fun access(): CloudAccess? = access(ACCESS)

  /** For the next call to Cloudflare. */
  suspend fun token(): String = call(TOKEN)?.getString(TOKEN) ?: throw NotLetInException()

  fun open(from: Context) {
    val place = find() ?: return
    context.packageManager.getLaunchIntentForPackage(place.packageName)?.let(from::startActivity)
  }

  private suspend fun access(method: String) = call(method)?.getString(ACCESS)?.let { CocoJson.decodeFromString(CloudAccess.serializer(), it) }

  /** Null: Coco isn't here, or says no. An [IOException]: it couldn't say. Some phones don't let one app start another. */
  private suspend fun call(method: String): Bundle? {
    val place = withContext(Dispatchers.IO) { find() } ?: return null
    val answer = withTimeoutOrNull(PATIENCE_MS) {
      calls.async {
        runCatching {
          val client = context.contentResolver.acquireUnstableContentProviderClient(place.authority) ?: throw IOException("Coco can't be reached")
          client.use { it.call(method, null, null) }
        }
      }.await()
    } ?: throw IOException("Coco didn't answer")
    val bundle = answer.getOrElse { Log.w("CocoCloud", "Coco didn't answer", it); throw IOException("Coco didn't answer", it) }
    if (bundle?.getBoolean(OFFLINE) == true) throw IOException("Coco has no connection")
    return bundle
  }

  companion object {
    /** The provider of Coco, and what it is asked. */
    const val ACTION = "app.coco.action.HUB"
    const val ASK = "ask"
    const val ACCESS = "access"
    const val TOKEN = "token"
    const val OFFLINE = "offline"
    const val DOWNLOAD = "https://github.com/oxcl/cocoparrot/releases/download/coco/coco.apk"
    private const val PATIENCE_MS = 20_000L

    /** Where to get it. */
    fun download(from: Context) = try {
      from.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD)))
    } catch (_: ActivityNotFoundException) {
      // No browser on this phone.
    }
  }
}

/** Coco isn't here, isn't signed in to Cloudflare, or the person took this app's access back. */
class NotLetInException : SetupException("Coco on this phone doesn't let this app in to Cloudflare. Open Coco, or turn sync on again.")

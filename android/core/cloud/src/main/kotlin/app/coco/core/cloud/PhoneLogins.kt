package app.coco.core.cloud

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.core.common.CocoApps
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One sign-in at Cloudflare for all Coco apps on a phone. The app that signed in keeps what renews it, which works once and so
 * can't be shared, and gives the others what Cloudflare accepts for the next hour or so ([CloudLoginProvider]).
 */
internal fun interface OtherLogins {
  /** Null when no other app is signed in, or none that may keep [files] there. An IOException when one couldn't say. */
  suspend fun token(files: Boolean): String?
}

/** Asks every app signed with the same key as this one. */
internal class PhoneLogins(private val context: Context) : OtherLogins {
  // Its own scope: a call into another app can't be cancelled.
  private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override suspend fun token(files: Boolean): String? {
    val authorities = withContext(Dispatchers.IO) {
      context.packageManager.queryIntentContentProviders(Intent(ACTION), 0).map { it.providerInfo }
        .filter { it.packageName != context.packageName && CocoApps.isOurs(context, it.packageName) }
        .map { it.authority }
    }
    val answers = withTimeoutOrNull(PATIENCE_MS) {
      authorities.map { a -> calls.async { runCatching { ask(a, files) }.onFailure { Log.w("CocoCloud", "$a didn't answer", it) } } }.awaitAll()
    } ?: throw IOException("The other Coco apps didn't answer")
    return answers.firstNotNullOfOrNull { it.getOrNull() } ?: answers.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw IOException(it) }
  }

  private fun ask(authority: String, files: Boolean): String? {
    val client = context.contentResolver.acquireUnstableContentProviderClient(authority) ?: throw IOException("$authority can't be reached")
    val answer = client.use { it.call(TOKEN, null, Bundle().apply { putBoolean(FILES, files) }) } ?: return null
    if (answer.getBoolean(OFFLINE)) throw IOException("$authority has no connection")
    return answer.getString(TOKEN)
  }

  internal companion object {
    const val ACTION = "app.coco.action.CLOUD_LOGIN"
    const val TOKEN = "token"
    const val FILES = "files"
    const val OFFLINE = "offline"
    private const val PATIENCE_MS = 20_000L

    /** What [caller] gets: only an app signed with the same key gets anything, and only from a sign-in of this app's own. */
    suspend fun answer(context: Context, caller: String?, files: Boolean, own: suspend (Boolean) -> String?): Bundle? {
      if (caller == null || !CocoApps.isOurs(context, caller)) {
        Log.w("CocoCloud", "$caller isn't a Coco app: nothing for it")
        return null
      }
      return try {
        own(files)?.let { Bundle().apply { putString(TOKEN, it) } }
      } catch (_: IOException) {
        Bundle().apply { putBoolean(OFFLINE, true) }
      }
    }
  }
}

/** Answers [PhoneLogins] of the other Coco apps. */
class CloudLoginProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage
    if (method != PhoneLogins.TOKEN) return null
    return runBlocking {
      PhoneLogins.answer(context, caller, extras?.getBoolean(PhoneLogins.FILES) == true) { files ->
        // A call can arrive before Application.onCreate is through, which sets CloudSync up; it runs on the main thread.
        withContext(Dispatchers.Main) {}
        CloudSync.sharedOrNull?.lend(files)
      }
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}

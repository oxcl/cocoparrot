package app.coco.cloud.cloudflare

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.cloud.CloudApp
import app.coco.cloud.server.CloudServer
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.Connection
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.common.CocoApps
import app.coco.core.network.CocoJson
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Answers the [CocoCloud] of the other Coco apps. Open to every app because they can't be named; it answers only those with our signature. */
class CloudProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage
    return runBlocking {
      // A call can arrive before Application.onCreate is through; it runs on the main thread.
      withContext(Dispatchers.Main) {}
      answer(context, caller, method, arg, CocoAuth.account, live = { CloudApp.of(context).server.liveAccess(it) }) { CloudApp.of(context).run { cloudflare to server::connectionFor } }
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

  internal companion object {
    /** [arg]: which app of the server's [caller] is; for [CocoCloud.LIVE] the access that wasn't taken. */
    suspend fun answer(context: Context, caller: String?, method: String, arg: String?, account: CocoAccount, live: suspend (String?) -> LiveAccess, cloud: () -> Pair<Cloudflare, suspend (String) -> Connection?>): Bundle? {
      if (caller == null || !CocoApps.isOurs(context, caller)) {
        Log.w("CocoCloud", "$caller isn't a Coco app: nothing for it")
        return null
      }
      return when (method) {
        CocoCloud.ASK, CocoCloud.CONNECT -> orWhyNot(caller) {
          val (cloudflare, connectionFor) = cloud()
          val connection = connectionFor(arg ?: return null)
          if (connection == null && method == CocoCloud.ASK) cloudflare.ask(caller)
          connection?.let { Bundle().apply { putString(CocoCloud.CONNECT, CocoJson.encodeToString(Connection.serializer(), it)) } }
        }
        CocoCloud.LIVE -> orWhyNot(caller) {
          try {
            Bundle().apply { putString(CocoCloud.LIVE, CocoJson.encodeToString(LiveAccess.serializer(), live(arg))) }
          } catch (e: NoLiveModelException) {
            e.message?.let { Bundle().apply { putString(CocoCloud.NOBODY, it) } }
          }
        }
        CocoCloud.NAME -> (cloud().first.account?.name ?: (account.state.value as? AccountState.SignedIn)?.user?.username)?.let { Bundle().apply { putString(CocoCloud.NAME, it) } }
        CocoCloud.RECEIVES -> Bundle().apply { putBoolean(CocoCloud.RECEIVES, account.isSignedIn) }
        else -> null
      }
    }

    private inline fun orWhyNot(caller: String, block: () -> Bundle?): Bundle? = try {
      block()
    } catch (_: IOException) {
      Bundle().apply { putBoolean(CocoCloud.OFFLINE, true) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("CocoCloud", "Nothing for $caller", e)
      Bundle().apply { putString(CocoCloud.ERROR, CloudServer.describe(e)) }
    }
  }
}

package app.coco.coco.cloud

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.coco.HubApp
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CocoHub
import app.coco.core.common.CocoApps
import app.coco.core.network.CocoJson
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Answers the [CocoHub] of the other Coco apps. Open to every app because they can't be named; it answers only those with our signature. */
class HubProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage
    return runBlocking {
      // A call can arrive before Application.onCreate is through; it runs on the main thread.
      withContext(Dispatchers.Main) {}
      answer(context, caller, method, { CocoAuth.account.isSignedIn }) { HubApp.of(context).cloudflare }
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

  internal companion object {
    suspend fun answer(context: Context, caller: String?, method: String, receives: () -> Boolean, cloudflare: () -> Cloudflare): Bundle? {
      if (caller == null || !CocoApps.isOurs(context, caller)) {
        Log.w("CocoCloud", "$caller isn't a Coco app: nothing for it")
        return null
      }
      fun access(a: CloudAccess?) = a?.let { Bundle().apply { putString(CocoHub.ACCESS, CocoJson.encodeToString(CloudAccess.serializer(), it)) } }
      return when (method) {
        CocoHub.ASK -> access(cloudflare().ask(caller))
        CocoHub.ACCESS -> access(cloudflare().accessFor(caller))
        CocoHub.TOKEN -> try {
          cloudflare().tokenFor(caller)?.let { Bundle().apply { putString(CocoHub.TOKEN, it) } }
        } catch (_: IOException) {
          Bundle().apply { putBoolean(CocoHub.OFFLINE, true) }
        }
        CocoHub.NAME -> cloudflare().state.value.account?.let { Bundle().apply { putString(CocoHub.NAME, it.name) } }
        CocoHub.RECEIVES -> Bundle().apply { putBoolean(CocoHub.RECEIVES, receives()) }
        else -> null
      }
    }
  }
}

package app.coco.core.handover

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.core.common.CocoApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException

/** Calls between Coco Calendar and the apps it rings for, on this phone and without a connection. The bodies are JSON (Contract.kt). */
object AppLink {
  /** Coco Calendar's provider, which takes reminders. */
  const val CALENDAR = "app.coco.action.CALENDAR_REMINDERS"

  /** The provider of an app that has reminders. */
  const val APP = "app.coco.action.REMINDER_APP"

  const val EXCHANGE = "exchange"
  const val SNOOZE = "snooze"
  const val NEWS = "news"

  internal const val BODY = "body"

  /** An app on this phone that can be called. */
  data class Peer(val packageName: String, val authority: String)

  /** The Coco apps with a provider for [action]. */
  fun find(context: Context, action: String): List<Peer> =
    context.packageManager.queryIntentContentProviders(Intent(action), 0).map { Peer(it.providerInfo.packageName, it.providerInfo.authority) }
      .filter { it.packageName != context.packageName && CocoApps.isOurs(context, it.packageName) }

  /** Blocking. Throws an [IOException] when the app doesn't answer: some phones don't let one app start another. */
  fun call(context: Context, to: Peer, method: String, body: String? = null): String {
    val answer = try {
      // An unstable client: if the other app crashes, this one doesn't go down with it.
      context.contentResolver.acquireUnstableContentProviderClient(to.authority)?.use { it.call(method, null, Bundle().apply { putString(BODY, body) }) }
    } catch (e: Exception) {
      throw IOException("${to.packageName} didn't answer", e)
    }
    return answer?.getString(BODY) ?: throw IOException("${to.packageName} didn't answer")
  }
}

/** The answering side of [AppLink]. Open to every app, because the Coco apps can't be named; it answers only those. */
abstract class AppLinkProvider : ContentProvider() {
  /** On a binder thread, once the application has started. Null: nothing to say to that. */
  protected abstract suspend fun answer(context: Context, caller: String, method: String, body: String): String?

  final override fun onCreate() = true

  final override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context?.applicationContext ?: return null
    val caller = callingPackage ?: return null
    if (!CocoApps.isOurs(context, caller)) {
      Log.w("CocoReminders", "$caller isn't a Coco app: no answer")
      return null
    }
    return runBlocking {
      // A call can arrive before Application.onCreate is through; it runs on the main thread.
      withContext(Dispatchers.Main) {}
      try {
        answer(context, caller, method, extras?.getString(AppLink.BODY).orEmpty())?.let { Bundle().apply { putString(AppLink.BODY, it) } }
      } catch (e: Exception) {
        Log.w("CocoReminders", "$method of $caller failed", e)
        null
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

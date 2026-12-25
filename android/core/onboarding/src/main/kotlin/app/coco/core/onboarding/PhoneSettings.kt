package app.coco.core.onboarding

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.PhoneAccount
import app.coco.core.auth.PhoneApps
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CloudSync
import app.coco.core.common.CocoApps
import app.coco.core.network.CocoJson
import app.coco.core.push.CocoPush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the person already settled in another Coco app on this phone ([appName]), so that this one needn't ask again: the way
 * in to their Cloudflare account, or a Coco account to sign in with, and how notifications arrive.
 */
data class PhoneSettings(
  val appName: String,
  val cloud: CloudAccess? = null,
  val account: PhoneAccount? = null,
  /** The id of a push transport (docs/SHARED.md §5). */
  val notifications: String? = null,
  /** AI was offered there, and turned down. */
  val noAi: Boolean = false,
) {
  companion object {
    // Its own scope: a call into another app can't be cancelled, and one that hangs must not hold up the first page.
    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The most complete answer of the other Coco apps; null when there is nothing to take over. */
    suspend fun find(context: Context): PhoneSettings? {
      val authorities = withContext(Dispatchers.IO) {
        context.packageManager.queryIntentContentProviders(Intent(ACTION), 0).map { it.providerInfo }
          .filter { it.packageName != context.packageName && CocoApps.isOurs(context, it.packageName) }
          .map { it.authority }
      }
      val others = withTimeoutOrNull(4_000) {
        authorities.map { a -> calls.async { runCatching { ask(context, a) }.onFailure { Log.w("CocoOnboarding", "$a didn't answer", it) }.getOrNull() } }.awaitAll()
      }.orEmpty().filterNotNull()
      // An account can only be used where this app knows its own server: one the build comes with.
      val account = CocoAuth.account.defaultServers.takeIf { it.isComplete }?.let { PhoneApps(context).accounts(it.authUrl).firstOrNull() }
      return merge(others, account)
    }

    internal fun merge(others: List<PhoneSettings>, account: PhoneAccount?): PhoneSettings? {
      val cloud = others.firstOrNull { it.cloud != null }
      val push = others.firstOrNull { it.notifications != null }
      val from = cloud?.appName ?: account?.appName ?: push?.appName ?: return null
      return PhoneSettings(from, cloud?.cloud, account.takeIf { cloud == null }, push?.notifications, others.any { it.noAi })
    }

    private fun ask(context: Context, authority: String): PhoneSettings? =
      context.contentResolver.acquireUnstableContentProviderClient(authority)?.use { it.call(GET, null, null) }?.let { b ->
        PhoneSettings(
          b.getString(APP_NAME) ?: return null,
          b.getString(CLOUD)?.let { CocoJson.decodeFromString(CloudAccess.serializer(), it) },
          notifications = b.getString(NOTIFICATIONS),
          noAi = b.getBoolean(NO_AI),
        )
      }

    internal const val ACTION = "app.coco.action.PHONE_SETTINGS"
    internal const val GET = "get"
    internal const val APP_NAME = "appName"
    internal const val CLOUD = "cloud"
    internal const val NOTIFICATIONS = "notifications"
    internal const val NO_AI = "noAi"
  }
}

/** Answers [PhoneSettings.find] of the other Coco apps. */
class PhoneSettingsProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage ?: return null
    if (method != PhoneSettings.GET) return null
    if (!CocoApps.isOurs(context, caller)) {
      Log.w("CocoOnboarding", "$caller isn't a Coco app: nothing for it")
      return null
    }
    // A call can arrive before Application.onCreate is through; it runs on the main thread.
    runBlocking { withContext(Dispatchers.Main) {} }
    return Bundle().apply {
      putString(PhoneSettings.APP_NAME, CocoAuth.config.appName)
      CloudSync.sharedOrNull?.state?.value?.access?.let { putString(PhoneSettings.CLOUD, CocoJson.encodeToString(CloudAccess.serializer(), it)) }
      putBoolean(PhoneSettings.NO_AI, OnboardingStore(context).noAi)
      // Coco Push's own way is about itself.
      if (CocoAuth.config.app != "push") putString(PhoneSettings.NOTIFICATIONS, CocoPush.choice.value)
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? = null
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}

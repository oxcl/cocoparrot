package app.coco.core.auth

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.core.common.CocoApps
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** The Coco account another app on this phone ([appName]) is signed in to. */
data class PhoneAccount(val username: String, val appName: String, internal val authority: String)

/**
 * Signing in with the account another Coco app on this phone already uses. That app never gives its own tokens or a
 * password away: it asks Coco Auth for a one-time code for this app (docs/auth/API.md, "Signing in another app"), and
 * this app opens a session of its own with it.
 */
interface PhoneSignIn {
  /** The accounts other apps are signed in to at [authUrl], each once. */
  suspend fun accounts(authUrl: String): List<PhoneAccount>

  /** A code that signs [account] in to [app] (CocoAccount.signInWithCode). */
  suspend fun code(account: PhoneAccount, app: String): String
}

/** How it stands with another Coco app on this phone that this one relies on. */
enum class PhoneAppState {
  MISSING,

  /** Nobody is signed in there, or another account is. */
  NOT_SIGNED_IN,

  /** Signed in with the same account. */
  READY,

  /** It is there and didn't answer: some phones don't let one app start another. */
  UNKNOWN,
}

/** Asks the [PhoneSignInProvider] of every app signed with the same key as this one. */
class PhoneApps(private val context: Context) : PhoneSignIn {
  // Its own scope: a call into another app can't be cancelled, and one that hangs must not hold up the sign-in screen.
  private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override suspend fun accounts(authUrl: String): List<PhoneAccount> = withTimeoutOrNull(LOOKUP_MS) {
    val providers = withContext(Dispatchers.IO) {
      context.packageManager.queryIntentContentProviders(Intent(ACTION), 0).map { it.providerInfo }
        .filter { it.packageName != context.packageName && CocoApps.isOurs(context, it.packageName) }
    }
    providers
      .map { p ->
        calls.async {
          val answer = runCatching { call(p.authority, ACCOUNT, null) }.getOrNull()
          if (answer?.getString(AUTH_URL) != authUrl) return@async null
          PhoneAccount(answer.getString(USERNAME) ?: return@async null, answer.getString(APP_NAME).orEmpty(), p.authority)
        }
      }
      .awaitAll().filterNotNull().distinctBy { it.username }
  }.orEmpty()

  /** Whether the Coco app [packageName] is here and signed in like [account]. */
  suspend fun state(packageName: String, account: CocoAccount): PhoneAppState {
    val provider = withContext(Dispatchers.IO) {
      context.packageManager.queryIntentContentProviders(Intent(ACTION), 0).map { it.providerInfo }
        .firstOrNull { it.packageName == packageName && CocoApps.isOurs(context, it.packageName) }
    } ?: return PhoneAppState.MISSING
    return withTimeoutOrNull(LOOKUP_MS) {
      calls.async {
        try {
          val client = context.contentResolver.acquireUnstableContentProviderClient(provider.authority) ?: return@async PhoneAppState.UNKNOWN
          val there = client.use { it.call(ACCOUNT, null, null) }
          val same = there?.getString(AUTH_URL) == account.servers.authUrl && there.getString(USERNAME) == account.user?.username
          if (same) PhoneAppState.READY else PhoneAppState.NOT_SIGNED_IN
        } catch (e: Exception) {
          Log.w("CocoAuth", "$packageName didn't answer", e)
          PhoneAppState.UNKNOWN
        }
      }.await()
    } ?: PhoneAppState.UNKNOWN
  }

  override suspend fun code(account: PhoneAccount, app: String): String {
    val answer = calls.async { call(account.authority, CODE, app) }.await()
      ?: throw IOException("${account.appName} didn't answer")
    answer.getString(ERROR)?.let { throw ApiException(answer.getInt(STATUS), it, answer.getString(MESSAGE) ?: it) }
    return answer.getString(CODE) ?: throw IOException("${account.appName} gave no code")
  }

  /** Through an unstable client: if the other app crashes, this one doesn't go down with it. */
  private fun call(authority: String, method: String, arg: String?): Bundle? =
    context.contentResolver.acquireUnstableContentProviderClient(authority)?.use { it.call(method, arg, null) }

  internal companion object {
    const val ACTION = "app.coco.action.PHONE_SIGN_IN"
    const val ACCOUNT = "account"
    const val CODE = "code"
    const val USERNAME = "username"
    const val APP_NAME = "appName"
    const val AUTH_URL = "authUrl"
    const val ERROR = "error"
    const val STATUS = "status"
    const val MESSAGE = "message"
    private const val LOOKUP_MS = 4_000L
  }
}

/** Answers [PhoneApps] of the other Coco apps: which account this app is signed in to, and a code for them. */
class PhoneSignInProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage ?: return null
    if (!CocoApps.isOurs(context, caller)) {
      Log.w("CocoAuth", "$caller isn't a Coco app: no sign-in for it")
      return null
    }
    return runBlocking {
      // A call can arrive before Application.onCreate is through, which sets CocoAuth up; it runs on the main thread.
      withContext(Dispatchers.Main) {}
      val account = CocoAuth.account
      when (method) {
        PhoneApps.ACCOUNT -> account.user?.let {
          Bundle().apply {
            putString(PhoneApps.USERNAME, it.username)
            putString(PhoneApps.APP_NAME, CocoAuth.config.appName)
            putString(PhoneApps.AUTH_URL, account.servers.authUrl)
          }
        }
        PhoneApps.CODE -> arg?.let { code(account, it) }
        else -> null
      }
    }
  }

  private suspend fun code(account: CocoAccount, app: String): Bundle? = Bundle().apply {
    try {
      putString(PhoneApps.CODE, account.codeFor(app))
    } catch (e: CancellationException) {
      throw e
    } catch (e: ApiException) {
      putString(PhoneApps.ERROR, e.code ?: "failed")
      putInt(PhoneApps.STATUS, e.status)
      putString(PhoneApps.MESSAGE, e.message)
    } catch (e: Exception) {
      Log.w("CocoAuth", "No code for $app", e)
      return null
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}

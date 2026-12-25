package app.coco.mail

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.push.CocoPush
import app.coco.core.push.NoPush
import app.coco.core.push.PushFollowUp
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushTransport
import app.coco.core.push.socket.SocketTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.TimeUnit

/** What the choice of notifications is about here, in the first-start screen and in Settings. */
const val NOTIFICATIONS_ABOUT = "How new mail reaches this phone once you are signed in. While Coco Mail is open, mail " +
  "appears at once whichever you choose."

/**
 * How this phone hears about new mail (docs/SHARED.md §5): the ways the build has, telling the server which one, and
 * for "Check now and then" the checking itself.
 */
object MailDelivery {
  private const val REGISTER = "register-push"
  private const val CHECK = "check-mail"

  private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

  /** The ways every build has; Google push comes with the build that includes it. */
  fun transports(account: CocoAccount): List<PushTransport> = listOf(
    SocketTransport(
      appName = MailBrand.appName,
      smallIcon = R.drawable.ic_notification,
      serverUrl = { account.servers.serverUrl },
      path = "/api/device/push/socket",
      auth = account,
      signedIn = { account.isSignedIn },
    ),
    NoPush(
      "Nothing stays running. The phone asks your server about every 15 minutes, so new mail may notify you a little late.",
      onStart = ::startChecking,
      onStop = ::stopChecking,
    ),
  )

  /** Tells the server how to reach this phone, once somebody is signed in and has chosen how. Retried until it works. */
  fun register(context: Context) {
    if (!CocoAuth.account.isSignedIn || CocoPush.choice.value == null) return
    val request = OneTimeWorkRequestBuilder<RegisterWorker>().setConstraints(online).build()
    WorkManager.getInstance(context).enqueueUniqueWork(REGISTER, ExistingWorkPolicy.REPLACE, request)
  }

  /** Before signing out: the server stops reaching this phone (best effort), and everything here that listens ends. */
  suspend fun letGo(context: Context, api: MailApi) {
    try {
      withTimeout(5_000) { api.setPush(PushRegistration("none")) }
    } catch (e: Exception) {
      // Offline: the server notices that the session is gone.
      Log.w("MailDelivery", "Couldn't tell the server to stop", e)
    }
    signedOut(context)
  }

  /** The account is gone from this phone: the choice stays, everything else ends. */
  fun signedOut(context: Context) {
    WorkManager.getInstance(context).cancelUniqueWork(REGISTER)
    Mail.settings.pushError.value = null
    CocoPush.signedOut(context)
    stopChecking(context)
  }

  private fun startChecking(context: Context) {
    val request = PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(CHECK, ExistingPeriodicWorkPolicy.KEEP, request)
  }

  private fun stopChecking(context: Context) {
    WorkManager.getInstance(context).cancelUniqueWork(CHECK)
    check(context).reset()
  }

  internal fun check(context: Context) = NewMailCheck(
    SharedPreferencesStore(context, "new_mail_check"),
    fetch = { Mail.api.newMail(it) },
    deliver = { CocoPush.dispatch(context.applicationContext, it) },
  )
}

/**
 * One check for new mail: what arrived since the last one goes the way a push goes ([deliver]). The server's `now` is
 * asked from next time; the ids handed on lately are remembered, so nothing is notified twice.
 */
class NewMailCheck(
  private val kv: KeyValueStore,
  private val fetch: suspend (since: Long?) -> NewMail,
  private val deliver: (Map<String, String>) -> Unit,
) {
  private val ids = ListSerializer(String.serializer())

  suspend fun run() {
    val answer = fetch(kv.getString(SINCE)?.toLongOrNull())
    val seen = kv.getString(SEEN)?.let { runCatching { CocoJson.decodeFromString(ids, it) }.getOrNull() }.orEmpty()
    val fresh = answer.items.filter { it["id"] !in seen }
    fresh.forEach(deliver)
    kv.putString(SEEN, CocoJson.encodeToString(ids, (seen + fresh.mapNotNull { it["id"] }).takeLast(REMEMBERED)))
    kv.putString(SINCE, answer.now.toString())
  }

  /** The next check starts from its own time: nothing that arrived before it is news. */
  fun reset() {
    kv.remove(SINCE)
    kv.remove(SEEN)
  }

  private companion object {
    const val SINCE = "since"
    const val SEEN = "seen"
    const val REMEMBERED = 100
  }
}

/** Sends the chosen way to the server (PUT /api/device/push). A server that can't deliver it keeps the old one. */
class RegisterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    return try {
      CocoPush.sync(applicationContext, force = true, Mail.api::setPush)
      Mail.settings.pushError.value = null
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("MailDelivery", "Couldn't register for notifications", e)
      Mail.settings.pushError.value = e.message ?: e.javaClass.simpleName
      if (e !is ApiException || e.isTemporary) Result.retry() else Result.failure()
    }
  }
}

/** Every 15 minutes while "Check now and then" is the way in use. A failed check is made up for by the next one. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn || CocoPush.registrar.server.value.has?.transport != "none") return Result.success()
    try {
      MailDelivery.check(applicationContext).run()
      PushFollowUp.idle()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("MailDelivery", "Couldn't check for new mail", e)
    }
    return Result.success()
  }
}

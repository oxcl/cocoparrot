package app.coco.core.handover

import android.annotation.SuppressLint
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.common.CrashReporter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** What an app has to be reminded of. Called on a worker thread, one at a time. */
interface ReminderSource {
  /** Everything to ring from [now] on, some weeks ahead: Coco Cloud rings it even when this app doesn't run any more. */
  suspend fun reminders(now: Long): List<AppReminder>

  /** Buttons tapped in Coco Cloud's reminders, oldest first. The same one can come twice. */
  suspend fun onAnswers(answers: List<AppAnswer>)
}

/** How it stands with Coco Cloud on this phone. */
enum class CloudAppState {
  /** Not asked yet. */
  UNKNOWN,

  /** Not on this phone, or too old for this. */
  MISSING,

  /** It is there and doesn't answer. */
  SILENT,

  /** The phone doesn't allow it all that alarms need. */
  SETUP,
  READY,
}

/**
 * An app's reminders, rung by Coco Cloud on the same phone (docs/SHARED.md §12). [publish] whenever something may have
 * changed: at start, after any change to the data or a sync.
 */
@SuppressLint("StaticFieldLeak") // the application's context
object CloudReminders {
  private class Installed(val context: Context, val source: ReminderSource, val clock: () -> Long)

  @Volatile private var installed: Installed? = null
  private val mutex = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> installed?.let { CrashReporter.record(it.context, e) } })

  private val _state = MutableStateFlow(CloudAppState.UNKNOWN)
  val state: StateFlow<CloudAppState> = _state.asStateFlow()

  /** Once, in `Application.onCreate`. */
  fun install(context: Context, source: ReminderSource, clock: () -> Long = System::currentTimeMillis) {
    installed = Installed(context.applicationContext, source, clock)
    _state.value = CloudAppState.UNKNOWN
  }

  /**
   * Hands Coco Cloud everything there is to ring, and takes the answers it has. Not cancelled half-way. When Coco Cloud doesn't
   * answer it is tried again later.
   */
  suspend fun publish() {
    if (!tryPublish()) installed?.let { PublishWorker.request(it.context) }
  }

  /** [publish] in the background, not tied to the caller's life. */
  fun requestPublish(): Job = scope.launch { publish() }

  /** False when Coco Cloud is there and didn't answer. */
  internal suspend fun tryPublish(): Boolean = withContext(Dispatchers.IO + NonCancellable) {
    mutex.withLock {
      val i = installed ?: return@withLock true
      val cloudApp = AppLink.find(i.context, AppLink.CLOUD).firstOrNull()
      if (cloudApp == null) {
        _state.value = CloudAppState.MISSING
        if (i.source.reminders(i.clock()).isNotEmpty()) CloudMissing.tell(i.context, i.clock())
        return@withLock true
      }
      CloudMissing.over(i.context)
      CloudMayPost.allow(i.context, cloudApp.packageName)
      try {
        var received = emptyList<AppAnswer>()
        // Each answer can change what comes next, so it is told again after them.
        repeat(MAX_ROUNDS) {
          val request = Exchange(ZoneId.systemDefault().id, i.source.reminders(i.clock()), received)
          val answer = exchange(i.context, cloudApp, request)
          _state.value = if (answer.ready) CloudAppState.READY else CloudAppState.SETUP
          if (answer.answers.isEmpty()) return@withLock true
          i.source.onAnswers(answer.answers)
          received = answer.answers
        }
        true
      } catch (_: IOException) {
        _state.value = CloudAppState.SILENT
        false
      }
    }
  }

  private fun exchange(context: Context, cloudApp: AppLink.Peer, request: Exchange): Exchanged {
    val answer = AppLink.call(context, cloudApp, AppLink.EXCHANGE, LinkJson.encodeToString(Exchange.serializer(), request))
    return try {
      LinkJson.decodeFromString(Exchanged.serializer(), answer)
    } catch (e: SerializationException) {
      throw IOException("Coco Cloud's answer can't be read: another version", e)
    }
  }

  /** The app's own Snooze button, for one that rings now. */
  fun requestSnooze(id: String, dueAt: Long): Job = scope.launch {
    val i = installed ?: return@launch
    val cloudApp = AppLink.find(i.context, AppLink.CLOUD).firstOrNull() ?: return@launch
    try {
      AppLink.call(i.context, cloudApp, AppLink.SNOOZE, LinkJson.encodeToString(Snooze.serializer(), Snooze(id, dueAt)))
    } catch (_: IOException) {
      _state.value = CloudAppState.SILENT
    }
  }

  private const val MAX_ROUNDS = 5
}

/** Put it in the manifest of an app with reminders, for [AppLink.APP]: Coco Cloud calls when there is an answer, or when it wants a fresh list. */
class ReminderAppProvider : AppLinkProvider() {
  override suspend fun answer(context: Context, caller: String, method: String, body: String): String? {
    if (method != AppLink.NEWS) return null
    CloudReminders.publish()
    return ""
  }
}

/** Tries [CloudReminders.publish] again when Coco Cloud didn't answer. Needs no network. */
class PublishWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = if (CloudReminders.tryPublish()) Result.success() else Result.retry()

  internal companion object {
    fun request(context: Context) {
      val work = OneTimeWorkRequestBuilder<PublishWorker>()
        .setInitialDelay(30, TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("reminders", ExistingWorkPolicy.KEEP, work)
    }
  }
}

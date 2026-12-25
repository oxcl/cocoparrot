package app.coco.core.push

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * What follows a notification, such as its translation. Messages arrive one after another on a single thread, so a
 * handler shows its notification there and leaves anything slow to [launch]: the next message (perhaps a one-time
 * code) is not held up. The process stays alive until the work is done: Android keeps it for the job of
 * [PushFollowUpWorker] (the own-connection transport's service keeps it anyway).
 */
object PushFollowUp {
  private const val TAG = "PushFollowUp"
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val running: MutableSet<Job> = ConcurrentHashMap.newKeySet()

  /** How Android is asked to keep the process until [idle] returns; tests replace it. */
  internal var keepAlive: (Context) -> Unit = ::enqueue

  /** Starts [block] and returns at once. A failure is logged and nothing else: the notification is already there. */
  fun launch(context: Context, block: suspend () -> Unit) {
    val job = scope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Work after a notification failed", e)
      }
    }
    running += job
    job.invokeOnCompletion { running -= job }
    keepAlive(context.applicationContext ?: context)
  }

  /** Returns once everything launched so far is done. */
  suspend fun idle() = running.toList().joinAll()

  private fun enqueue(context: Context) {
    val request = OneTimeWorkRequestBuilder<PushFollowUpWorker>()
    // Before Android 12 expedited work is a foreground service with a notification of its own; plain work starts at once too.
    if (Build.VERSION.SDK_INT >= 31) request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
    // Appended: a worker already finishing doesn't wait for this work, the next one does.
    runCatching { WorkManager.getInstance(context).enqueueUniqueWork("coco-push-follow-up", ExistingWorkPolicy.APPEND_OR_REPLACE, request.build()) }
      .onFailure { Log.w(TAG, "Couldn't ask Android to keep the app running", it) }
  }
}

/** Runs for as long as [PushFollowUp] has work, which is all it is for. */
class PushFollowUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    PushFollowUp.idle()
    return Result.success()
  }
}

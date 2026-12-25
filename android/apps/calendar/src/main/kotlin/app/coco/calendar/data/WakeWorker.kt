package app.coco.calendar.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.calendar.CalendarApp
import app.coco.core.network.ApiException

/**
 * Tells the server when the next alarm is due, as soon as there is a network. Work of its own: [SyncWorker] looks at the
 * alarms while it runs, and would replace itself.
 */
class WakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result =
    try {
      (applicationContext as CalendarApp).registration.sendWake()
      Result.success()
    } catch (e: ApiException) {
      // The server doesn't know this phone now: the next sync registers it, and tells it this too.
      if (e.isUnauthorized || e.isForbidden) Result.success() else Result.retry()
    } catch (_: Exception) {
      Result.retry()
    }

  companion object {
    fun request(context: Context) {
      val work = OneTimeWorkRequestBuilder<WakeWorker>().setConstraints(online).build()
      WorkManager.getInstance(context).enqueueUniqueWork("wake", ExistingWorkPolicy.REPLACE, work)
    }
  }
}

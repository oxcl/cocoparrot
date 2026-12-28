package app.coco.calendar.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.calendar.CalendarApp
import app.coco.core.auth.CocoAuth
import app.coco.core.handover.CloudReminders
import app.coco.core.network.ApiException
import app.coco.core.push.CocoPush
import java.util.concurrent.TimeUnit

internal val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** Syncs with the server when online and signed in: soon after a change, and every hour, so what was changed elsewhere is not missed without push. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    // Also when nothing changed: the list only goes so far ahead.
    CloudReminders.publish()
    if (!CocoAuth.account.isSignedIn) return Result.success()
    val app = applicationContext as CalendarApp
    return try {
      CocoPush.start(app)
      // Registering keeps the Coco Auth session alive and the server's way to this phone current.
      runCatching { app.registration.register() }
      app.sync.sync()
      CloudReminders.publish()
      Result.success()
    } catch (e: ApiException) {
      if (e.isUnauthorized || e.isForbidden) Result.success() else Result.retry()
    } catch (e: Exception) {
      Result.retry()
    }
  }

  companion object {
    /** Soon: a change was made here, or the server nudged this phone. Several requests become one run. */
    fun request(context: Context) {
      val work = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(online)
        .setInitialDelay(2, TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("sync-now", ExistingWorkPolicy.REPLACE, work)
    }

    fun schedulePeriodic(context: Context) {
      val work = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
        .setConstraints(online)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, work)
    }
  }
}

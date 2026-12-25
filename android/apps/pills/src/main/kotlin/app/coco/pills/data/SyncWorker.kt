package app.coco.pills.data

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
import app.coco.core.auth.CocoAuth
import app.coco.core.network.ApiException
import app.coco.core.push.CocoPush
import app.coco.core.handover.CalendarReminders
import app.coco.pills.PillsApp
import java.io.IOException
import java.util.concurrent.TimeUnit

internal val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** Syncs with the server when online, soon after a change. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    val app = applicationContext as PillsApp
    return try {
      CocoPush.start(app)
      // Registering keeps the Coco Auth session alive and the server's way to this phone current.
      val registered = runCatching { app.registration.register() }
      app.sync.sync()
      CalendarReminders.publish()
      if (registered.exceptionOrNull() is IOException) Result.retry() else Result.success()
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

  }
}

/** Every few hours, also with no account and no network: Calendar gets a fresh list, and what is missed is written down. Then a sync. */
class KeepUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    CalendarReminders.publish()
    if (CocoAuth.account.isSignedIn) SyncWorker.request(applicationContext)
    return Result.success()
  }

  companion object {
    fun schedule(context: Context) {
      val work = PeriodicWorkRequestBuilder<KeepUpWorker>(3, TimeUnit.HOURS).build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.UPDATE, work)
    }
  }
}

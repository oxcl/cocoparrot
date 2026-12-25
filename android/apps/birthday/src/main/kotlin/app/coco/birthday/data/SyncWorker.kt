package app.coco.birthday.data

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
import app.coco.birthday.BirthdayApp
import app.coco.core.network.ApiException
import java.util.concurrent.TimeUnit

/** Syncs when there is a connection: after every change, and now and then so that the session stays alive (it ends after 30 idle days). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = try {
    BirthdayApp.of(applicationContext).data.sync()
    Result.success()
  } catch (e: ApiException) {
    // What it refuses once it refuses again; the screen says why.
    if (e.status in 400..499) Result.failure() else Result.retry()
  } catch (_: java.io.IOException) {
    Result.retry()
  }

  companion object {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun request(context: Context) {
      val work = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
      WorkManager.getInstance(context).enqueueUniqueWork("sync", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    fun schedule(context: Context) {
      val work = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.DAYS).setConstraints(online).build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("daily sync", ExistingPeriodicWorkPolicy.KEEP, work)
    }
  }
}

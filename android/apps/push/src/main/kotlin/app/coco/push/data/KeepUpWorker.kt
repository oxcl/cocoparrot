package app.coco.push.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.network.ApiException
import app.coco.push.PushApp
import java.util.concurrent.TimeUnit

/** Registers once a day, so that the session doesn't end from lack of use; and once more as soon as there is a connection ([soon]). */
class KeepUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = try {
    PushApp.of(applicationContext).registration.register()
    Result.success()
  } catch (e: ApiException) {
    if (e.status in 400..499) Result.failure() else Result.retry()
  } catch (e: java.io.IOException) {
    Result.retry()
  }

  companion object {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork(
      "keep-up", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<KeepUpWorker>(1, TimeUnit.DAYS).setConstraints(online).build(),
    )

    fun soon(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
      "register", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<KeepUpWorker>().setConstraints(online).build(),
    )
  }
}

package app.coco.cloud.data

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
import app.coco.cloud.CloudApp
import java.util.concurrent.TimeUnit

/** Registers once a day, so that the session doesn't end from lack of use, and looks after the server; and once more as soon as there is a connection ([soon]). */
class KeepUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result = try {
    val app = CloudApp.of(applicationContext)
    app.registration.run { if (WAKE in tags) sendWake() else register() }
    if (DAILY in tags) app.server.keepUp()
    Result.success()
  } catch (e: ApiException) {
    if (e.status in 400..499) Result.failure() else Result.retry()
  } catch (e: java.io.IOException) {
    Result.retry()
  }

  companion object {
    private const val WAKE = "wake"
    private const val DAILY = "daily"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork(
      "keep-up", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<KeepUpWorker>(1, TimeUnit.DAYS).addTag(DAILY).setConstraints(online).build(),
    )

    fun soon(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
      "register", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<KeepUpWorker>().setConstraints(online).build(),
    )

    /** The next alarm is at another time: the server hears it as soon as there is a connection. */
    fun wake(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
      WAKE, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<KeepUpWorker>().addTag(WAKE).setConstraints(online).build(),
    )
  }
}

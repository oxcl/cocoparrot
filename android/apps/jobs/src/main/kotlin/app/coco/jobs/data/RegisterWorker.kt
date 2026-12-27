package app.coco.jobs.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.auth.CocoAuth
import app.coco.core.network.ApiException
import app.coco.core.handover.CalendarReminders
import app.coco.core.push.CocoPush
import java.util.concurrent.TimeUnit

/** Once a day (when online): register again, which keeps the Coco Auth session alive and the server's copy right. */
class RegisterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    // Brings the connection back, should Android have ended it for good.
    CocoPush.start(applicationContext)
    return try {
      Registration.register(applicationContext)
      // What changed somewhere else since the app was open.
      CalendarReminders.publish()
      Result.success()
    } catch (e: ApiException) {
      if (e.isUnauthorized || e.isForbidden) Result.success() else Result.retry()
    } catch (e: Exception) {
      Result.retry()
    }
  }

  companion object {
    fun schedule(context: Context) {
      val request = PeriodicWorkRequestBuilder<RegisterWorker>(1, TimeUnit.DAYS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("register", ExistingPeriodicWorkPolicy.KEEP, request)
    }
  }
}

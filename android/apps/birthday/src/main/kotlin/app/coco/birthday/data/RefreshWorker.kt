package app.coco.birthday.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.birthday.BirthdayApp
import app.coco.core.auth.CocoAuth
import app.coco.core.network.ApiException
import java.util.concurrent.TimeUnit

/** Now and then the list is read again, which keeps the Coco Auth session alive while nobody opens the app (it ends after 30 idle days). */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    return try {
      BirthdayApp.of(applicationContext).birthdays.refresh()
      Result.success()
    } catch (e: ApiException) {
      if (e.isUnauthorized || e.isForbidden) Result.success() else Result.retry()
    } catch (_: Exception) {
      Result.retry()
    }
  }

  companion object {
    fun schedule(context: Context) {
      val request = PeriodicWorkRequestBuilder<RefreshWorker>(5, TimeUnit.DAYS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.KEEP, request)
    }
  }
}

package app.coco.dialer.data

import android.content.Context
import android.provider.ContactsContract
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
import app.coco.dialer.DialerApp
import java.util.concurrent.TimeUnit

private const val WATCH = "watch"

/** Syncs while the app isn't open: every hour for what changed on the server, and soon after the phone's contacts change. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val done = DialerApp.of(applicationContext).data.syncContacts()
    if (WATCH in tags) {
      // Watching ends with every change it sees. What failed is done by the hourly one.
      watch(applicationContext)
      return Result.success()
    }
    return if (done) Result.success() else Result.retry()
  }

  companion object {
    private fun online() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)

    fun schedule(context: Context) {
      val hourly = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
        .setConstraints(online().build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
        .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, hourly)
      watch(context, ExistingWorkPolicy.KEEP)
    }

    private fun watch(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
      val onChange = OneTimeWorkRequestBuilder<SyncWorker>()
        .addTag(WATCH)
        .setConstraints(
          online().addContentUriTrigger(ContactsContract.AUTHORITY_URI, true)
            .setTriggerContentUpdateDelay(10, TimeUnit.SECONDS).setTriggerContentMaxDelay(2, TimeUnit.MINUTES).build(),
        )
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork(WATCH, policy, onChange)
    }

    fun stop(context: Context) {
      WorkManager.getInstance(context).run {
        cancelUniqueWork("sync")
        cancelUniqueWork(WATCH)
      }
    }
  }
}

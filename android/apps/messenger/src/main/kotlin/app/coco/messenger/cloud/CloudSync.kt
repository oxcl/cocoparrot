package app.coco.messenger.cloud

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.coco.core.push.CocoPush
import java.util.concurrent.TimeUnit

/** Entry points that queue background cloud work. Everything retries until the network is back. */
object CloudSync {
  private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

  private inline fun <reified W : androidx.work.ListenableWorker> request(data: Data = Data.EMPTY): OneTimeWorkRequest =
    OneTimeWorkRequestBuilder<W>()
      .setConstraints(online)
      .setInputData(data)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()

  /** Uploads every SMS not yet in the cloud (new messages, or the full history after registering). */
  fun syncNow(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("sync", ExistingWorkPolicy.APPEND_OR_REPLACE, request<SyncWorker>())
  }

  /** Re-uploads specific messages (after their sent/failed status changed). */
  fun upsert(context: Context, ids: List<Long>) {
    if (!CloudConfig(context).isRegistered || ids.isEmpty()) return
    val data = Data.Builder().putLongArray(MessageWorker.KEY_IDS, ids.toLongArray()).build()
    WorkManager.getInstance(context).enqueueUniqueWork("messages", ExistingWorkPolicy.APPEND_OR_REPLACE, request<MessageWorker>(data))
  }

  /** Brings the files of this phone's MMS that the server asks for. */
  fun bringFiles(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("files", ExistingWorkPolicy.APPEND_OR_REPLACE, request<FilesWorker>())
  }

  /** Fetches messages queued in the web app and sends them. [urgent] when woken by a push. */
  fun checkOutbox(context: Context, urgent: Boolean = false) {
    if (!CloudConfig(context).isRegistered) return
    val builder = OneTimeWorkRequestBuilder<OutboxWorker>().setConstraints(online)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
    if (urgent) builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
    WorkManager.getInstance(context).enqueueUniqueWork("outbox", ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build())
  }

  fun reportOutbox(context: Context, outboxId: String, sent: Boolean, error: String?) {
    val data = Data.Builder()
      .putString(OutboxReportWorker.KEY_ID, outboxId)
      .putBoolean(OutboxReportWorker.KEY_SENT, sent)
      .putString(OutboxReportWorker.KEY_ERROR, error)
      .build()
    WorkManager.getInstance(context).enqueue(request<OutboxReportWorker>(data))
  }

  /** Tells the server how to reach this phone, and hears what it can deliver. Retried until online. */
  fun sendPush(context: Context) {
    if (!CloudConfig(context).isRegistered || CocoPush.choice.value == null) return
    WorkManager.getInstance(context).enqueueUniqueWork("push", ExistingWorkPolicy.REPLACE, request<PushWorker>())
  }

  fun uploadCrashes(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("crashes", ExistingWorkPolicy.KEEP, request<CrashUploadWorker>())
  }

  /** Drops everything queued for this registration (the periodic worker stays: it does nothing while unregistered). */
  fun cancelQueued(context: Context) {
    val wm = WorkManager.getInstance(context)
    listOf("sync", "messages", "files", "outbox", "push", "changes", "cloud-actions", "settings").forEach { wm.cancelUniqueWork(it) }
  }

  /** Pulls read state / spam / trash changed on other clients and applies it to this phone. */
  fun pullChanges(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    val req = OneTimeWorkRequestBuilder<ChangesWorker>().setConstraints(online)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      .build()
    WorkManager.getInstance(context).enqueueUniqueWork("changes", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
  }

  /** Re-reads this phone's SIMs and tells the server (e.g. after the phone permission was granted). */
  fun registerLines(context: Context) {
    CloudConfig(context).linesRegisteredAt = 0
    syncNow(context)
  }

  /** Tells the server what was done on this phone, as soon as it is online. */
  fun sendChanges(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("cloud-actions", ExistingWorkPolicy.APPEND_OR_REPLACE, request<ChangesUpWorker>())
  }

  /** Tells the server what was set here, and takes over what was set on other phones. */
  fun saveSettings(context: Context) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("settings", ExistingWorkPolicy.REPLACE, request<SettingsWorker>())
  }

  /** Safety net: every 15 minutes, upload anything missed and check the web outbox. */
  fun schedulePeriodic(context: Context) {
    val periodic = PeriodicWorkRequestBuilder<PeriodicWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork("periodic", ExistingPeriodicWorkPolicy.KEEP, periodic)
  }
}

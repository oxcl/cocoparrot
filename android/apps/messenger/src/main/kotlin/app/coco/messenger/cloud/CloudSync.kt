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
  enum class Action(val wire: String) { UPSERT("upsert"), READ("read"), DELETE("delete"), SPAM("spam") }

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

  /** Re-uploads specific messages (e.g. after their sent/failed status changed). */
  fun upsert(context: Context, ids: List<Long>) = action(context, Action.UPSERT, ids)

  fun action(context: Context, action: Action, ids: List<Long>) {
    if (!CloudConfig(context).isRegistered || ids.isEmpty()) return
    val data = Data.Builder().putString(MessageWorker.KEY_ACTION, action.wire).putLongArray(MessageWorker.KEY_IDS, ids.toLongArray()).build()
    WorkManager.getInstance(context).enqueueUniqueWork("messages", ExistingWorkPolicy.APPEND_OR_REPLACE, request<MessageWorker>(data))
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
    listOf("sync", "messages", "outbox", "push", "changes", "cloud-actions").forEach { wm.cancelUniqueWork(it) }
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

  /** Marks a conversation read for this user, queued until online. */
  fun cloudRead(context: Context, lineId: Int, addressKey: String, until: Long? = null) =
    cloudAction(context, Data.Builder().putString(CloudActionWorker.KEY_KIND, "read").putInt(CloudActionWorker.KEY_LINE, lineId)
      .putString(CloudActionWorker.KEY_ADDRESS_KEY, addressKey).putLong(CloudActionWorker.KEY_UNTIL, until ?: 0).build())

  /** Sends through a line on another phone (via the server), queued until online. */
  fun cloudSend(context: Context, lineId: Int, address: String, body: String, clientId: String = java.util.UUID.randomUUID().toString()) =
    cloudAction(context, Data.Builder().putString(CloudActionWorker.KEY_KIND, "send").putInt(CloudActionWorker.KEY_LINE, lineId)
      .putString(CloudActionWorker.KEY_ADDRESS, address).putString(CloudActionWorker.KEY_BODY, body)
      .putString(CloudActionWorker.KEY_CLIENT_ID, clientId).build())

  /** Spam/trash on messages of another phone, queued until online. */
  fun cloudMessageAction(context: Context, ids: List<String>, action: String) =
    cloudAction(context, Data.Builder().putString(CloudActionWorker.KEY_KIND, "message").putStringArray(CloudActionWorker.KEY_IDS, ids.toTypedArray())
      .putString(CloudActionWorker.KEY_ACTION, action).build())

  private fun cloudAction(context: Context, data: Data) {
    if (!CloudConfig(context).isRegistered) return
    WorkManager.getInstance(context).enqueueUniqueWork("cloud-actions", ExistingWorkPolicy.APPEND_OR_REPLACE, request<CloudActionWorker>(data))
  }

  /** Safety net: every 15 minutes, upload anything missed and check the web outbox. */
  fun schedulePeriodic(context: Context) {
    val periodic = PeriodicWorkRequestBuilder<PeriodicWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork("periodic", ExistingPeriodicWorkPolicy.KEEP, periodic)
  }
}

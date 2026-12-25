package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.coco.messenger.R
import app.coco.core.auth.CocoAuth
import app.coco.core.common.CrashReporter
import app.coco.core.network.ApiException
import app.coco.core.push.CocoPush
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.MessengerItems
import app.coco.core.push.CocoNotifier
import app.coco.messenger.sms.SmsSender

private const val TAG = "CocoCloud"
private const val BATCH = 300

internal fun SmsMessage.toUpload(context: Context) =
  UploadMessage(id, threadId, SimLines.uploadSubId(context, subId), address, body, type, date, read)

/**
 * Runs [block] with the authenticated client (registered phones only); maps errors to retry/failure. A server that fails
 * for now (5xx) is tried again up to [serverRetries] times, being offline up to 20 times.
 */
private suspend fun CoroutineWorker.withApi(serverRetries: Int = 20, block: suspend (CloudApi, CloudConfig) -> Unit): androidx.work.ListenableWorker.Result {
  val config = CloudConfig(applicationContext)
  if (!config.isRegistered || !CocoAuth.account.isSignedIn) return androidx.work.ListenableWorker.Result.success()
  return try {
    block(Cloud.api(applicationContext), config)
    config.lastError = null
    androidx.work.ListenableWorker.Result.success()
  } catch (e: Exception) {
    Log.w(TAG, "Cloud request failed", e)
    config.lastError = when {
      e !is ApiException -> e.message ?: e.javaClass.simpleName
      e.isUnauthorized -> "Signed out: sign in again in Settings"
      else -> "Server said ${e.status}: ${e.message}"
    }
    val retries = if (e !is ApiException) 20 else if (e.isTemporary) serverRetries else 0
    if (runAttemptCount < retries) androidx.work.ListenableWorker.Result.retry() else androidx.work.ListenableWorker.Result.failure()
  }
}

/** Uploads all SMS with an id above the last uploaded one, in batches. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, config -> uploadNew(applicationContext, api, config) }

  companion object {
    suspend fun uploadNew(context: Context, api: CloudApi, config: CloudConfig) {
      val repo = SmsRepository(context)
      val stale = System.currentTimeMillis() - config.linesRegisteredAt > 24 * 3_600_000L
      if (stale || SimLines.own(context).isEmpty()) registerLines(context, api)
      while (true) {
        val batch = repo.messagesAfter(config.lastUploadedId, BATCH)
        if (batch.isEmpty()) break
        // A SIM the server doesn't know yet (swapped in): register it first so its messages get their own line.
        if (SimLines.knowsSims(context) && batch.any { it.subId >= 0 && SimLines.own(context).none { o -> o.subId == it.subId } }) {
          registerLines(context, api)
        }
        api.uploadMessages(batch.map { it.toUpload(context) })
        config.lastUploadedId = batch.last().id
      }
      // A phone with no SIM info gets its line on first upload; learn its id.
      if (SimLines.own(context).isEmpty()) registerLines(context, api)
      config.lastSyncAt = System.currentTimeMillis()
      Cloud.notifyChanged()
    }

    suspend fun registerLines(context: Context, api: CloudApi) {
      SimLines.saveOwn(context, api.registerLines(SimLines.discover(context)))
    }
  }
}

/** Re-uploads changed messages or reports read/delete/spam actions. */
class MessageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    val ids = inputData.getLongArray(KEY_IDS)?.toList().orEmpty()
    when (val action = inputData.getString(KEY_ACTION)) {
      CloudSync.Action.UPSERT.wire -> {
        val messages = SmsRepository(applicationContext).messagesByIds(ids)
        if (messages.isNotEmpty()) api.uploadMessages(messages.map { it.toUpload(applicationContext) })
      }
      null -> Unit
      else -> ids.chunked(BATCH).forEach { api.action(it, action) }
    }
  }

  companion object {
    const val KEY_ACTION = "action"
    const val KEY_IDS = "ids"
  }
}

/** Claims messages written in the web app and sends them as SMS. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ -> sendPending(applicationContext, api) }

  // Used when the work runs expedited on Android 11 and older.
  override suspend fun getForegroundInfo(): ForegroundInfo {
    val n = NotificationCompat.Builder(applicationContext, MessengerItems.CHANNEL_SYNC)
      .setSmallIcon(R.drawable.ic_stat_message)
      .setContentTitle(applicationContext.getString(R.string.sending_from_web))
      .setPriority(NotificationCompat.PRIORITY_MIN)
      .build()
    return ForegroundInfo(0xC0C0, n)
  }

  companion object {
    suspend fun sendPending(context: Context, api: CloudApi) {
      val config = CloudConfig(context)
      for (item in api.claimOutbox()) {
        // Handed out again because the server never heard back: already sent (or sending) here, don't send twice.
        if (config.outboxHandled(item.id)) continue
        try {
          config.markOutboxHandled(item.id)
          SmsSender.send(context, item.address, item.body, outboxId = item.id, subId = item.subId)
        } catch (e: Exception) {
          Log.w(TAG, "Failed to send outbox ${item.id}", e)
          api.reportOutbox(item.id, sent = false, error = e.message ?: "Send failed")
        }
      }
    }
  }
}

class OutboxReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    val id = inputData.getString(KEY_ID) ?: return@withApi
    api.reportOutbox(id, inputData.getBoolean(KEY_SENT, false), inputData.getString(KEY_ERROR))
  }

  companion object {
    const val KEY_ID = "id"
    const val KEY_SENT = "sent"
    const val KEY_ERROR = "error"
  }
}

/** Tells the server how to reach this phone; always sent, so an interrupted earlier one can't leave the server behind. */
class PushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ -> CocoPush.sync(applicationContext, force = true, api::setPush) }
}

/**
 * Every 15 min: upload anything missed and check for messages queued on the web. After a server error the next run is the
 * retry (backing off instead could put it hours away).
 */
class PeriodicWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi(serverRetries = 0) { api, config ->
    CocoPush.start(applicationContext) // if Android didn't let it listen in the background before
    SyncWorker.uploadNew(applicationContext, api, config)
    OutboxWorker.sendPending(applicationContext, api)
    ChangesWorker.apply(applicationContext, api, config)
  }
}

/**
 * Applies what changed on other clients to this phone: conversations this user read elsewhere are marked read in the
 * SMS database (and their notifications cleared); messages of this phone that were deleted or marked spam elsewhere
 * are removed from the SMS database (the cloud keeps them in Trash / Spam).
 */
class ChangesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, config -> apply(applicationContext, api, config) }

  override suspend fun getForegroundInfo(): ForegroundInfo {
    val n = NotificationCompat.Builder(applicationContext, MessengerItems.CHANNEL_SYNC)
      .setSmallIcon(R.drawable.ic_stat_message)
      .setContentTitle(applicationContext.getString(R.string.syncing))
      .setPriority(NotificationCompat.PRIORITY_MIN)
      .build()
    return ForegroundInfo(0xC0C1, n)
  }

  companion object {
    suspend fun apply(context: Context, api: CloudApi, config: CloudConfig) {
      val repo = SmsRepository(context)
      val deviceId = config.deviceId
      var since = config.changesCursor
      repeat(10) { // at most 10 pages per run
        val res = api.changes(since)
        for (s in res.states) {
          Cloud.markLocalRead(context, s.lineId, s.addressKey, s.readUntil)
        }
        for (m in res.messages) {
          if (m.deviceId == deviceId && (m.trashed || m.spam) && repo.message(m.localId) != null) repo.delete(m.localId)
          // Its conversation's notification goes (whichever phone it arrived on).
          if (m.trashed || m.spam) CocoNotifier.cancelThread(context, conversationId(m.lineId, m.addressKey))
        }
        since = res.cursor
        config.changesCursor = since
        if (res.states.size < 1000 && res.messages.size < 1000) {
          Cloud.notifyChanged()
          return
        }
      }
      Cloud.notifyChanged()
    }
  }
}

/** Cloud actions started from notifications (read, reply via another phone, spam/trash), retried until online. */
class CloudActionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    // Only a few tries on a server error (some minutes): the actions queued behind this one wait for it.
    val result = withApi(serverRetries = 4) { api, _ ->
      val d = inputData
      try {
        when (d.getString(KEY_KIND)) {
          "read" -> api.setState(
            d.getInt(KEY_LINE, -1), d.getString(KEY_ADDRESS_KEY) ?: return@withApi,
            StateRequest(read = true, until = d.getLong(KEY_UNTIL, 0).takeIf { it > 0 }),
          )
          "send" -> api.send(
            d.getInt(KEY_LINE, -1), d.getString(KEY_ADDRESS) ?: return@withApi, d.getString(KEY_BODY) ?: return@withApi,
            d.getString(KEY_CLIENT_ID) ?: return@withApi,
          )
          "message" -> api.messageAction(d.getStringArray(KEY_IDS)?.toList().orEmpty(), d.getString(KEY_ACTION) ?: return@withApi)
        }
      } catch (e: ApiException) {
        if (e.isUnauthorized || e.isTemporary) throw e
        // Not allowed / gone: retrying won't help, and failing would cancel the actions queued after this one.
        Log.w(TAG, "Cloud action refused: ${e.status}")
        if (e.isForbidden) CloudConfig(applicationContext).lastError = "Not allowed: your account lacks that permission"
      }
      Cloud.notifyChanged()
    }
    // Never end in failure: that would cancel every action queued behind this one.
    return if (result == Result.failure()) Result.success() else result
  }

  companion object {
    const val KEY_KIND = "kind"
    const val KEY_LINE = "line"
    const val KEY_ADDRESS_KEY = "addressKey"
    const val KEY_ADDRESS = "address"
    const val KEY_BODY = "body"
    const val KEY_IDS = "ids"
    const val KEY_ACTION = "action"
    const val KEY_UNTIL = "until"
    const val KEY_CLIENT_ID = "clientId"
  }
}

class CrashUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    for (file in CrashReporter.pending(applicationContext)) {
      api.reportCrash(file.readText())
      CrashReporter.markUploaded(file)
    }
  }
}

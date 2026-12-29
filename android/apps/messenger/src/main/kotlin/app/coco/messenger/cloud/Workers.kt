package app.coco.messenger.cloud

import android.content.Context
import android.net.ConnectivityManager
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
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.mms.MmsFiles
import app.coco.messenger.mms.MmsSender
import app.coco.messenger.notify.MessengerItems
import app.coco.core.push.CocoNotifier
import app.coco.messenger.sms.SmsSender
import java.io.IOException

private const val TAG = "CocoCloud"
private const val BATCH = 300

internal fun SmsMessage.toUpload(context: Context, spam: Boolean) =
  UploadMessage(id, threadId, SimLines.uploadSubId(context, subId), address, sender, body, type, date, read, attachments.map { UploadAttachment(it.type, it.name) }, spam)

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

/** Uploads all SMS and MMS with an id above the last uploaded one, in batches, then what was done with them. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, config -> uploadNew(applicationContext, api, config) }

  companion object {
    suspend fun uploadNew(context: Context, api: CloudApi, config: CloudConfig) {
      val repo = SmsRepository(context)
      val stale = System.currentTimeMillis() - config.linesRegisteredAt > 24 * 3_600_000L
      if (stale || SimLines.own(context).isEmpty()) registerLines(context, api)
      suspend fun uploadAll(next: () -> List<SmsMessage>, sent: (Long) -> Unit) {
        while (true) {
          val batch = next()
          if (batch.isEmpty()) return
          // A SIM the server doesn't know yet (swapped in): register it first so its messages get their own line.
          if (SimLines.knowsSims(context) && batch.any { it.subId >= 0 && SimLines.own(context).none { o -> o.subId == it.subId } }) {
            registerLines(context, api)
          }
          upload(context, api, batch)
          sent(batch.last().id)
        }
      }
      uploadAll({ repo.messagesAfter(config.lastUploadedId, BATCH) }) { config.lastUploadedId = it }
      uploadAll({ repo.mmsAfter(config.lastUploadedMmsId, BATCH) }) { config.lastUploadedMmsId = it }
      // A phone with no SIM info gets its line on first upload; learn its id.
      if (SimLines.own(context).isEmpty()) registerLines(context, api)
      Unsent.send(context, api, phoneToo = true)
      if (!config.marksKept) CloudSync.pullChanges(context)
      config.lastSyncAt = System.currentTimeMillis()
      Cloud.notifyChanged()
    }

    suspend fun upload(context: Context, api: CloudApi, messages: List<SmsMessage>) {
      val hidden = PhoneState.get(context).hidden()
      api.uploadMessages(messages.map { m -> m.toUpload(context, spam = hidden[m.id]?.let { it.spam && it.date == m.date } == true) })
      if (messages.any { it.attachments.isNotEmpty() }) CloudSync.bringFiles(context)
    }

    suspend fun registerLines(context: Context, api: CloudApi) {
      SimLines.saveOwn(context, api.registerLines(SimLines.discover(context)))
    }
  }
}

/** Re-uploads changed messages. */
class MessageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    val messages = SmsRepository(applicationContext).messagesByIds(inputData.getLongArray(KEY_IDS)?.toList().orEmpty())
    if (messages.isNotEmpty()) SyncWorker.upload(applicationContext, api, messages)
  }

  companion object {
    const val KEY_IDS = "ids"
  }
}

/**
 * Brings the server the files of this phone's MMS, newest first, for the web and other phones. On a connection that is paid
 * by use only those of the last days: the others wait for Wi-Fi ([PeriodicWorker] asks again).
 */
class FilesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    val repo = SmsRepository(applicationContext)
    val network = applicationContext.getSystemService(ConnectivityManager::class.java)
    val tried = HashSet<String>()
    while (true) {
      val wanted = api.wantedFiles().filter { tried.add(it.id) }
      if (wanted.isEmpty()) return@withApi
      for (w in wanted) {
        val message = repo.message(w.localId)
        if (message != null && message.date < System.currentTimeMillis() - RECENT && network.isActiveNetworkMetered) return@withApi
        val file = message?.attachments?.getOrNull(w.n)?.let { repo.file(it, MOST) }
        if (file == null) api.cantBring(w.id) else api.bringFile(w.id, file)
      }
    }
  }

  private companion object {
    const val RECENT = 3 * 24 * 3_600_000L
    /** What the server takes. */
    const val MOST = 10 * 1024 * 1024
  }
}

/** Claims messages written on the web or another phone, and sends them. */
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
          val pictures = try {
            item.attachments.map { a -> MmsFiles.new(context, if (a.type == "image/gif") "send.gif" else "send").also { it.writeBytes(api.fileToSend(a.id!!)) } }
          } catch (e: IOException) {
            Log.w(TAG, "No connection for the pictures of ${item.id}", e)
            continue // it is handed out again
          }
          config.markOutboxHandled(item.id)
          if (pictures.isEmpty() && groupOf(item.address) == null) SmsSender.send(context, item.address, item.body, outboxId = item.id, subId = item.subId)
          else MmsSender.send(context, item.address, item.body, pictures.map { MmsFiles.uri(context, it) }, item.subId, outboxId = item.id)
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
    CloudSync.bringFiles(applicationContext)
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
      CloudSync.saveSettings(context)
      val repo = SmsRepository(context)
      val deviceId = config.deviceId
      if (!config.marksKept && SimLines.own(context).isNotEmpty()) { // before that nothing is known to be this phone's
        keepAllMarks(context, api)
        config.marksKept = true
      }
      Cloud.keepDrafts(context, api)
      var since = config.changesCursor
      repeat(10) { // at most 10 pages per run
        val res = api.changes(since)
        for (s in res.states) {
          Cloud.markLocalRead(context, s.lineId, s.addressKey, s.readUntil)
          Cloud.keepMarks(context, s)
        }
        for (m in res.messages) {
          if (!m.trashed) PhoneState.get(context).trust(m.addressKey, !m.spam)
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

    /** Everything starred, pinned and archived so far, for the time this phone has no account any more. */
    private suspend fun keepAllMarks(context: Context, api: CloudApi) {
      var since = 0L
      do {
        val res = api.changes(since)
        res.states.forEach { Cloud.keepMarks(context, it) }
        val more = res.states.size >= 1000 && res.cursor > since
        since = res.cursor
      } while (more)
    }
  }
}

/** What was done on this phone while the server couldn't be told ([Unsent]). */
class ChangesUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ -> Unsent.send(applicationContext, api) }
}

/** The person's settings, the same on all their phones ([SavedSettings]). */
class SettingsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ -> Cloud.savedSettings(applicationContext).sync(applicationContext, api) }
}

class CrashUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork() = withApi { api, _ ->
    for (file in CrashReporter.pending(applicationContext)) {
      api.reportCrash(file.readText())
      CrashReporter.markUploaded(file)
    }
  }
}

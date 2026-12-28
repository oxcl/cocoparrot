package app.coco.messenger.mms

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.MessengerItems
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

private const val TAG = "MmsDownload"

/**
 * Getting an MMS. The network only sends a notice of it: that is kept as a message first, so nothing is lost when the
 * download fails; then Android fetches it over the SIM's MMS connection into a file of ours. It is tried again for two days, and
 * whenever the person asks.
 */
object MmsDownload {
  /** When to try again after each try, in minutes; also if Android never says how it went. */
  private val WAITS = longArrayOf(3, 10, 60, 6 * 60, 12 * 60, 24 * 60)
  /** The person asked: that one isn't followed by others. */
  private const val ASKED = -1

  const val ID = "id"
  const val TRY = "try"
  const val FILE = "file"

  private val running = ConcurrentHashMap<Long, Long>()

  fun running(id: Long): Boolean = running[id]?.let { System.currentTimeMillis() - it < TimeUnit.MINUTES.toMillis(WAITS[0]) } == true

  fun arrived(context: Context, pdu: ByteArray, subId: Int) {
    val notice = MmsPdu.notice(pdu, System.currentTimeMillis()) ?: return
    val id = MmsStore(context).keepNotice(notice, subId)
    // Announced again although it is here: the network didn't hear that.
    if (MmsStore(context).waiting(id) == null) confirm(context, notice.transaction, subId) else start(context, id, 0)
  }

  /** The person's own try. */
  fun again(context: Context, id: Long) {
    if (!running(id)) start(context, id, ASKED)
  }

  fun start(context: Context, id: Long, attempt: Int) {
    val waiting = MmsStore(context).waiting(id) ?: return
    if (waiting.expiresAt != null && waiting.expiresAt < System.currentTimeMillis()) return
    if (attempt in WAITS.indices) {
      WorkManager.getInstance(context).enqueue(
        OneTimeWorkRequestBuilder<MmsRetryWorker>().setInitialDelay(WAITS[attempt], TimeUnit.MINUTES).setInputData(workDataOf(ID to id, TRY to attempt + 1)).build(),
      )
    }
    if (running(id)) return
    running[id] = System.currentTimeMillis()
    Cloud.notifyChanged()
    val file = MmsFiles.new(context, "$id.pdu")
    try {
      val scheme = Uri.parse(waiting.location).scheme?.lowercase()
      require(scheme == "http" || scheme == "https") { "Not a web address" }
      val sms = SimLines.smsManager(context, waiting.subId)
      val location = if (sms.carrierConfigValues.getBoolean(SmsManager.MMS_CONFIG_APPEND_TRANSACTION_ID)) waiting.location + waiting.transaction else waiting.location
      val done = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, MmsDownloadedReceiver::class.java).setData(Uri.parse("coco-mms:${file.name}")) // tells the tries apart
          .putExtra(ID, id).putExtra(TRY, attempt).putExtra(FILE, file.name),
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE, // Android adds how it went
      )
      sms.downloadMultimediaMessage(context, location, MmsFiles.uri(context, file), null, done)
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't start the download", e)
      failed(context, id, attempt)
    }
  }

  /** Android is done with try [attempt]; what it got is in [file]. */
  fun finished(context: Context, id: Long, attempt: Int, file: File, ok: Boolean) {
    try {
      if (!ok) return failed(context, id, attempt)
      val store = MmsStore(context)
      val waiting = store.waiting(id) ?: return // another try was first
      val content = MmsPdu.content(file.readBytes())
      if (!store.complete(id, content)) return
      running -= id
      SmsRepository(context).message(id)?.let { MessengerItems.notify(context, MessengerItems.fromSms(context, it)) }
      upload(context, id)
      confirm(context, waiting.transaction, waiting.subId)
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't keep the message", e)
      failed(context, id, attempt)
    } finally {
      file.delete()
    }
  }

  private fun failed(context: Context, id: Long, attempt: Int) {
    running -= id
    Cloud.notifyChanged()
    // Said once, and not again with every try.
    if (attempt == 0) SmsRepository(context).message(id)?.let { MessengerItems.notify(context, MessengerItems.fromSms(context, it)) }
    if (attempt == 0) upload(context, id)
  }

  /** New to the server, or known to it as not downloaded yet. */
  private fun upload(context: Context, id: Long) {
    CloudSync.syncNow(context)
    CloudSync.upsert(context, listOf(id))
  }

  private fun confirm(context: Context, transaction: String, subId: Int) {
    if (transaction.isEmpty()) return
    try {
      val file = MmsFiles.new(context, "ok.pdu")
      file.writeBytes(MmsPdu.received(transaction))
      SimLines.smsManager(context, subId).sendMultimediaMessage(context, MmsFiles.uri(context, file), null, null, null)
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't confirm", e) // the network announces it again, and it is known then
    }
  }
}

/** The network's notice of an MMS (only the default SMS app gets it). */
class MmsDeliverReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
    val pdu = intent.getByteArrayExtra("data") ?: return
    val subId = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
    inBackground(context) { MmsDownload.arrived(context, pdu, subId) }
  }
}

class MmsDownloadedReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val file = MmsFiles.named(context, intent.getStringExtra(MmsDownload.FILE) ?: return)
    val ok = resultCode == Activity.RESULT_OK
    if (!ok) Log.w(TAG, "Android couldn't download: $resultCode, HTTP ${intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)}")
    inBackground(context) { MmsDownload.finished(context, intent.getLongExtra(MmsDownload.ID, 0), intent.getIntExtra(MmsDownload.TRY, 0), file, ok) }
  }
}

internal fun BroadcastReceiver.inBackground(context: Context, block: () -> Unit) {
  val pending = goAsync()
  (context.applicationContext as CocoApp).scope.launch {
    try {
      block()
    } catch (e: Exception) {
      Log.e(TAG, "MMS failed", e)
    } finally {
      pending.finish()
    }
  }
}

class MmsRetryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    MmsDownload.start(applicationContext, inputData.getLong(MmsDownload.ID, 0), inputData.getInt(MmsDownload.TRY, 0))
    return Result.success()
  }
}

/** Files that Android's MMS service writes and reads, and attachments handed to the app that opens them. */
class MmsFiles : FileProvider() {
  companion object {
    private fun dir(context: Context) = File(context.cacheDir, "mms").apply { mkdirs() }

    /** A file of its own for every use; those of yesterday go. */
    fun new(context: Context, name: String): File {
      val now = System.currentTimeMillis()
      dir(context).listFiles()?.filter { now - it.lastModified() > TimeUnit.DAYS.toMillis(1) }?.forEach { it.delete() }
      return File(dir(context), "${java.util.UUID.randomUUID()}-$name")
    }

    fun named(context: Context, name: String) = File(dir(context), File(name).name)

    /** Where the file [id] of the server is kept. */
    fun kept(context: Context, id: String) = named(context, KEPT + id)

    fun forgetKept(context: Context) = dir(context).listFiles()?.filter { it.name.startsWith(KEPT) }?.forEach { it.delete() }

    private const val KEPT = "server-"

    fun uri(context: Context, file: File): Uri = getUriForFile(context, "${context.packageName}.mms", file)
  }
}

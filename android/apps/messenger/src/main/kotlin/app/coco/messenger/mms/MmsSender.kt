package app.coco.messenger.mms

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony.Mms
import android.telephony.SmsManager
import android.util.Log
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.MessengerItems
import java.util.UUID

private const val TAG = "MmsSender"

/** Sending pictures: kept as a message first, then handed to Android, which sends it over the SIM's MMS connection. */
object MmsSender {
  const val ID = "id"
  const val FILE = "file"

  /** Room for the addresses and the names of the parts. */
  private const val AROUND = 4 * 1024

  /** Throws when nothing was kept (a picture that can't be read, a SIM without MMS). Later trouble shows on the message. */
  fun send(context: Context, address: String, text: String, pictures: List<Uri>, subId: Int) {
    val config = SimLines.smsManager(context, subId).carrierConfigValues
    if (!config.getBoolean(SmsManager.MMS_CONFIG_MMS_ENABLED, true)) throw IllegalStateException("Your network doesn't offer picture messages (MMS).")
    val limits = MmsLimits.of(config)
    val written = text.takeIf { it.isNotBlank() }?.let { MmsPart("text/plain", "text.txt", ByteArray(0), it) }
    val shrunk = MmsPictures.fit(context, pictures, limits.bytes - AROUND - text.toByteArray().size, limits.side)
    val content = shrunk + listOfNotNull(written)
    val id = MmsStore(context).keepOutgoing(address, listOf(smil(content)) + content, subId)
    hand(context, id)
    CloudSync.syncNow(context)
  }

  /** One that failed, as it is. */
  fun again(context: Context, id: Long) = hand(context, id)

  private fun hand(context: Context, id: Long) {
    val store = MmsStore(context)
    store.setBox(id, Mms.MESSAGE_BOX_OUTBOX)
    Cloud.notifyChanged()
    try {
      val m = store.outgoing(id) ?: error("The message is gone")
      val file = MmsFiles.new(context, "send.pdu")
      file.writeBytes(MmsPdu.request(UUID.randomUUID().toString(), listOf(dialable(m.address)), m.parts))
      val done = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, MmsSentReceiver::class.java).setData(Uri.parse("coco-mms:${file.name}")).putExtra(ID, id).putExtra(FILE, file.name),
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE, // Android adds how it went
      )
      SimLines.smsManager(context, m.subId).sendMultimediaMessage(context, MmsFiles.uri(context, file), null, null, done)
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't start sending", e)
      finished(context, id, e.message ?: "Android didn't take it")
    }
  }

  /** The network has it, or it failed because of [error]. */
  fun finished(context: Context, id: Long, error: String?) {
    MmsStore(context).setBox(id, if (error == null) Mms.MESSAGE_BOX_SENT else Mms.MESSAGE_BOX_FAILED)
    Cloud.notifyChanged()
    CloudSync.upsert(context, listOf(id))
    if (error != null) SmsRepository(context).message(id)?.let { MessengerItems.notSent(context, it, error) }
  }

  private fun dialable(address: String) = address.mapNotNull { if (it.isDigit()) it.digitToInt().digitToChar() else it.takeIf { c -> c in "+*#" } }.joinToString("")

  /** How an old phone lays it out: a page for each picture, the text on the last. */
  internal fun smil(parts: List<MmsPart>): MmsPart {
    val (texts, pictures) = parts.partition { it.text != null }
    val pages = pictures.mapIndexed { i, p ->
      val text = if (i == pictures.lastIndex) texts.joinToString("") { "<text src=\"${it.name}\" region=\"Text\"/>" } else ""
      "<par dur=\"5000ms\"><img src=\"${p.name}\" region=\"Image\"/>$text</par>"
    }.joinToString("")
    val layout = "<layout><root-layout/><region id=\"Image\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\" fit=\"meet\"/>" +
      "<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\" fit=\"scroll\"/></layout>"
    return MmsPart("application/smil", "smil.xml", ByteArray(0), "<smil><head>$layout</head><body>$pages</body></smil>")
  }
}

/** Android's answer for an MMS it sent. */
class MmsSentReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val code = resultCode
    val refusal = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA)?.let(MmsPdu::refusal)
    if (code != Activity.RESULT_OK) Log.w(TAG, "Android couldn't send: $code, HTTP ${intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)}")
    inBackground(context) {
      intent.getStringExtra(MmsSender.FILE)?.let { MmsFiles.named(context, it).delete() }
      MmsSender.finished(context, intent.getLongExtra(MmsSender.ID, 0), if (code == Activity.RESULT_OK) refusal?.let { "The network refused it: $it" } else problem(code))
    }
  }

  private fun problem(code: Int): String = when (code) {
    SmsManager.MMS_ERROR_DATA_DISABLED, SmsManager.MMS_ERROR_NO_DATA_NETWORK -> "Pictures go over mobile data. Turn it on and try again."
    SmsManager.MMS_ERROR_INVALID_APN, SmsManager.MMS_ERROR_CONFIGURATION_ERROR -> "The phone has no MMS settings for your network."
    SmsManager.MMS_ERROR_MMS_DISABLED_BY_CARRIER -> "Your network doesn't offer picture messages (MMS)."
    else -> "The network didn't take it."
  }
}

package app.coco.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import app.coco.core.common.CocoApps
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Who writes down speech on this phone, word by word and without a connection: Coco Dictation. */
interface PhoneVoice {
  fun isHere(): Boolean

  /** Null: it isn't here, has no language yet, or can't be reached. */
  suspend fun listen(): PhoneSpeech?
}

/** One speech. Every call may throw an [IOException] when Coco Dictation is gone. */
interface PhoneSpeech {
  suspend fun hear(samples: ShortArray): String
  suspend fun finish(): String
  fun close()
}

/** The connection to Coco Dictation. It gets the sound from here, so that only the app one speaks into needs the microphone. */
class PhoneDictation(private val context: Context) : PhoneVoice {
  private fun find(): ComponentName? = context.packageManager.queryIntentServices(Intent(ACTION), 0)
    .firstOrNull { CocoApps.isOurs(context, it.serviceInfo.packageName) }
    ?.serviceInfo?.let { ComponentName(it.packageName, it.name) }

  override fun isHere() = find() != null

  /** Opens it where a language is chosen, or the page to get it. */
  fun open(from: Context) {
    val app = find()?.let { from.packageManager.getLaunchIntentForPackage(it.packageName) }
    if (app != null) from.startActivity(app) else CocoApps.get(from, "dictation")
  }

  override suspend fun listen(): PhoneSpeech? = withContext(Dispatchers.IO) {
    val place = find() ?: return@withContext null
    val connected = CompletableDeferred<IBinder?>()
    val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.complete(service) }
      override fun onServiceDisconnected(name: ComponentName) = Unit // its calls throw from now on
      override fun onNullBinding(name: ComponentName) { connected.complete(null) }
    }
    var speech: ISpeech? = null
    try {
      // Some phones don't let one app start another.
      if (context.bindService(Intent().setComponent(place), connection, Context.BIND_AUTO_CREATE)) {
        speech = withTimeoutOrNull(PATIENCE_MS) { connected.await() }?.let { IDictation.Stub.asInterface(it).listen() }
      }
    } catch (e: Exception) {
      if (e !is RemoteException && e !is RuntimeException) throw e
      Log.w("CocoVoice", "Coco Dictation didn't answer", e)
    } finally {
      if (speech == null) runCatching { context.unbindService(connection) }
    }
    speech?.let { Speech(it, connection) }
  }

  private inner class Speech(private val speech: ISpeech, private val connection: ServiceConnection) : PhoneSpeech {
    private var open = true

    override suspend fun hear(samples: ShortArray): String = ask { speech.hear(bytesOf(samples)) }

    override suspend fun finish(): String = ask { speech.finish() }.also { close(over = true) }

    override fun close() = close(over = false)

    private suspend fun ask(call: () -> String): String = withContext(Dispatchers.IO) {
      try {
        call().trim()
      } catch (e: Exception) {
        if (e !is RemoteException && e !is RuntimeException) throw e
        throw IOException("Coco Dictation stopped", e)
      }
    }

    private fun close(over: Boolean) {
      if (!open) return
      open = false
      if (!over) runCatching { speech.cancel() }
      runCatching { context.unbindService(connection) }
    }
  }

  companion object {
    /** Coco Dictation's service ([IDictation]). */
    const val ACTION = "app.coco.action.DICTATION"
    private const val PATIENCE_MS = 10_000L
  }
}

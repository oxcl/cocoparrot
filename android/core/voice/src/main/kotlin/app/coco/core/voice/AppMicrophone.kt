package app.coco.core.voice

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.coco.core.network.ApiException
import app.coco.core.ui.Hearing
import app.coco.core.ui.LEVEL_MS
import app.coco.core.ui.Microphone
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the person is told when speaking didn't lead to text. */
sealed interface VoiceProblem {
  /** Nobody can write it down: [phone] says whether Coco Dictation is here (then it lacks a language), [offline] whether the server could once there is a connection. */
  data class Nobody(val phone: Boolean, val offline: Boolean) : VoiceProblem

  /** The recording is kept for another try. */
  class NotWritten(val reason: String, val again: () -> Unit) : VoiceProblem
  data class Broken(val reason: String) : VoiceProblem
  data object Silence : VoiceProblem
}

/**
 * The microphone of an app. The person's server writes the recording down when there is a connection and it does that ([cloud], null
 * when nobody is signed in); else Coco Dictation on this phone does, word by word. It is also who gets the recording when the server
 * fails, so that nothing is said twice. One field at a time. For the main thread.
 */
@Stable
class AppMicrophone(
  private val scope: CoroutineScope,
  private val cloud: () -> CloudVoice?,
  private val online: () -> Boolean,
  private val phone: PhoneVoice,
  private val record: () -> Flow<ShortArray>,
) : Microphone {
  override var field: Any? by mutableStateOf(null)
    private set
  override var hearing: Hearing? by mutableStateOf(null)
    private set
  override val levels = mutableStateListOf<Float>()

  var problem: VoiceProblem? by mutableStateOf(null)
    private set

  private var job: Job? = null
  private var stopped = false

  fun dismiss() { problem = null }

  override fun listen(field: Any, onText: (String) -> Unit) = run(field) {
    val server = cloud()?.takeIf { online() && does(it) }
    val speech = if (server == null) phone.listen() else null
    if (server == null && speech == null) {
      problem = VoiceProblem.Nobody(phone = phone.isHere(), offline = cloud() != null && !online())
      return@run
    }
    try {
      hearing = if (speech != null) Hearing.Live else Hearing.Recording
      val heard = ArrayList<ShortArray>()
      try {
        record().takeWhile { !stopped && heard.size < MOST }.collect { piece ->
          heard += piece
          levels += loudness(piece)
          if (levels.size > WAVE) levels.removeRange(0, levels.size - WAVE)
          speech?.hear(piece)?.let(onText)
        }
        speech?.finish()?.let(onText)
      } catch (e: IOException) {
        problem = VoiceProblem.Broken(e.message ?: "The microphone stopped")
        return@run
      }
      if (server != null) write(server, heard, onText)
    } finally {
      speech?.close()
    }
  }

  override fun done() {
    if (hearing == Hearing.Starting) cancel() else stopped = true
  }

  override fun cancel() {
    job?.cancel()
    job = null
    rest()
  }

  private fun run(field: Any, work: suspend () -> Unit) {
    cancel()
    problem = null
    stopped = false
    this.field = field
    hearing = Hearing.Starting
    job = scope.launch {
      work()
      rest() // not when cancelled: then somebody else may be speaking already
    }
  }

  private fun rest() {
    field = null
    hearing = null
    levels.clear()
  }

  private suspend fun does(server: CloudVoice): Boolean = try {
    withTimeoutOrNull(PATIENCE_MS) { server.isOn() } == true
  } catch (e: Exception) {
    if (e is CancellationException) throw e
    false
  }

  private suspend fun write(server: CloudVoice, heard: List<ShortArray>, onText: (String) -> Unit) {
    val field = field ?: return
    hearing = Hearing.Writing
    val text = try {
      server.write(wavOf(heard))
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      here(heard) ?: run {
        val reason = if (e is ApiException) e.message else null
        problem = VoiceProblem.NotWritten(reason ?: "Your server can't be reached.") { run(field) { write(server, heard, onText) } }
        return
      }
    }
    if (text.isEmpty()) problem = VoiceProblem.Silence else onText(text)
  }

  /** What Coco Dictation makes of a recording, null when it can't. */
  private suspend fun here(heard: List<ShortArray>): String? {
    val speech = phone.listen() ?: return null
    return try {
      heard.forEach { speech.hear(it) }
      speech.finish()
    } catch (_: IOException) {
      null
    } finally {
      speech.close()
    }
  }

  private companion object {
    const val PATIENCE_MS = 4_000L

    /** Ten minutes: what the server takes at once (20 MB). */
    const val MOST = 10 * 60 * 1000 / LEVEL_MS

    /** More bars than any screen is wide. */
    const val WAVE = 400
  }
}

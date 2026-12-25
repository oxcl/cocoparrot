package app.coco.assistant.call

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import kotlin.concurrent.thread
import kotlin.math.log10

/** How loud each side is right now, 0 to 1, for the picture on the card. */
class Levels {
  @Volatile var user = 0f
    internal set
  @Volatile var coco = 0f
    internal set
}

/** Something that was said: a WAV, and when it [began] (the phone's running time). */
class Recording(val wav: ByteArray, val began: Long)

/** The open microphone, without what the loudspeaker says. Cuts what it hears into sentences. */
class Microphone(
  private val levels: Levels,
  onlyNear: Boolean,
  /** Every 10 ms of sound that isn't muted, on the recorder's thread. */
  private val onPiece: (ShortArray) -> Unit,
  private val onSaid: (Recording) -> Unit,
  /** Android has taken the microphone away. */
  private val onLost: () -> Unit,
) {
  private val near = if (onlyNear) NearVoice() else null
  private val ears = Utterances()
  private var recorder: AudioRecord? = null
  private var effects = emptyList<AudioEffect>()
  private var reading: Thread? = null
  private var began = 0L
  @Volatile private var closed = false
  @Volatile private var finishing = false

  @Volatile var muted = false

  /** Someone is speaking right now. */
  val hearing get() = !muted && ears.hearing

  /** The user has finished, whatever else is to be heard. */
  fun finish() {
    finishing = true
  }

  @SuppressLint("MissingPermission") // the card asks for it before it starts a conversation
  @Synchronized fun open() {
    if (closed) return
    val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    // The source of phone calls: the phone's own echo canceller belongs to it.
    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(size * 2, RATE))
    this.recorder = recorder
    if (recorder.state != AudioRecord.STATE_INITIALIZED) throw MicrophoneBusy()
    effects = listOfNotNull(
      if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId) else null,
      if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId) else null,
    ).onEach { it.enabled = true }
    recorder.startRecording()
    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw MicrophoneBusy()
    reading = thread(name = "microphone") {
      Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
      val piece = ShortArray(RATE / 100)
      while (!closed) {
        val count = recorder.read(piece, 0, piece.size)
        if (count == piece.size) hear(piece) else if (count < 0) {
          if (!closed) onLost()
          break
        }
      }
    }
  }

  @Synchronized fun close() {
    closed = true
    // Also ends a waiting read.
    recorder?.run { if (recordingState == AudioRecord.RECORDSTATE_RECORDING) stop() }
    reading?.join()
    effects.forEach(AudioEffect::release)
    recorder?.release()
    levels.user = 0f
  }

  /** On the recorder's thread. */
  internal fun hear(piece: ShortArray) {
    near?.pass(piece)
    if (muted) {
      ears.forget()
      levels.user = 0f
      return
    }
    onPiece(piece)
    levels.user = level(piece)
    val before = ears.hearing
    val said = ears.hear(piece) ?: if (finishing) ears.finish() else null
    finishing = false
    if (!before && ears.hearing) began = SystemClock.elapsedRealtime()
    if (said != null) onSaid(Recording(wav(said), began))
  }

  /** From a quiet room to a loud voice. */
  private fun level(samples: ShortArray) = ((20 * log10(loudness(samples) / 32768f + 1e-6f) + 52) / 36).coerceIn(0f, 1f)
}

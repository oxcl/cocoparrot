package app.coco.assistant.call

import android.content.Context
import android.media.AudioAttributes
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/** How loud each side is right now, 0 to 1, for the picture on the card. */
class Levels {
  @Volatile var user = 0f
    internal set
  @Volatile var coco = 0f
    internal set
}

/**
 * The microphone and loudspeaker of a call. It listens from [listen] on, before there is a connection; what is said until
 * [connected] is kept and sent then (see [Backlog]).
 */
class VoiceAudio(context: Context, private val levels: Levels, onlyNear: Boolean) {
  // Its defaults use the phone's own echo canceller and noise suppressor.
  val module: JavaAudioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext)
    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    .setAudioBufferCallback { buffer, _, _, sampleRate, _, time ->
      onRecorded(buffer, sampleRate)
      time
    }
    .setPlaybackSamplesReadyCallback { levels.coco = level(shorts(ByteBuffer.wrap(it.data))) }
    .createAudioDeviceModule()

  private val near = if (onlyNear) NearVoice() else null
  private var backlog: Backlog? = null

  /** Hears nothing for now: the other side then takes it that the user has finished. */
  @Volatile var hushed = false

  /** Pieces still to wait for once connected. */
  private var settling = SETTLE_PIECES
  @Volatile private var connected = false
  /** Also gets every piece that isn't muted, on the recorder's thread. */
  @Volatile var tap: ((piece: ShortArray, sampleRate: Int) -> Unit)? = null
  @Volatile private var muted = false
  @Volatile private var diverted: ((ShortArray, Int) -> Unit)? = null

  fun listen() {
    if (!module.requestStartRecording()) throw MicrophoneBusy()
  }

  fun connected() {
    connected = true
  }

  /** From now on hands every piece, what has waited first, to [to] (on the recorder's thread) instead of to the call. */
  fun divert(to: (piece: ShortArray, sampleRate: Int) -> Unit) {
    diverted = to
  }

  fun mute(muted: Boolean) {
    this.muted = muted
    module.setMicrophoneMute(muted)
  }

  /** Nothing of what the other side says is heard. */
  fun quiet(on: Boolean) = module.setSpeakerMute(on)

  /** Lets go of the microphone; before the connection is closed. */
  fun stop() = module.requestStopRecording()

  fun close() {
    module.release()
    levels.user = 0f
    levels.coco = 0f
  }

  /** On the recorder's thread, before WebRTC gets the [buffer]. */
  private fun onRecorded(buffer: ByteBuffer, sampleRate: Int) {
    val samples = shorts(buffer)
    near?.pass(samples)
    if (!muted) tap?.invoke(samples, sampleRate)
    if (hushed) samples.fill(0)
    levels.user = level(samples)
    diverted?.let { to ->
      backlog?.takeAll()?.forEach { to(it, sampleRate) }
      to(samples, sampleRate)
      return
    }
    // WebRTC reports the connection a moment before it takes sound for it.
    if (connected && settling > 0) settling--
    (backlog ?: Backlog(sampleRate).also { backlog = it }).pass(samples, sending = settling == 0)
    view(buffer).put(samples)
  }

  private fun view(buffer: ByteBuffer) = (buffer.duplicate().clear() as ByteBuffer).order(ByteOrder.nativeOrder()).asShortBuffer()

  private fun shorts(buffer: ByteBuffer) = view(buffer).let { ShortArray(it.remaining()).also(it::get) }

  /** From a quiet room to a loud voice. */
  private fun level(samples: ShortArray) = ((20 * log10(loudness(samples) / 32768f + 1e-6f) + 52) / 36).coerceIn(0f, 1f)

  private companion object {
    const val SETTLE_PIECES = 10
  }
}

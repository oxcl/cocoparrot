package app.coco.assistant.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.coco.assistant.voice.RATE
import app.coco.assistant.voice.Talk
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder

val VOICE_SOUND: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

/** Another app holds the microphone. */
class MicrophoneBusy : Exception()

/**
 * The microphone and loudspeaker of a call, with [talk] in between: WebRTC sends what that gives back for each piece of the microphone,
 * and the model's voice sounds here, not from WebRTC itself, so that it can be held back. Both the way of a phone call, for the
 * phone to take that voice out of the microphone. [silent]: the model isn't heard. [onPiece]: everything the microphone hears, on its thread.
 */
class CallAudio(context: Context, private val talk: Talk, private val silent: Boolean = false, private val onPiece: (ShortArray) -> Unit = {}) {
  // By itself it uses the phone's own echo canceller and noise suppressor.
  val module: JavaAudioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext)
    .setAudioAttributes(VOICE_SOUND)
    .setInputSampleRate(RATE)
    .setOutputSampleRate(VOICE_RATE)
    .setAudioBufferCallback { buffer, _, _, _, _, time ->
      val view = shorts(buffer)
      val piece = ShortArray(view.remaining()).also { view.duplicate().get(it) }
      onPiece(piece)
      view.put(talk.hear(piece))
      time
    }
    .createAudioDeviceModule()
    .apply { setSpeakerMute(true) }

  private var player: AudioTrack? = null
  private var closed = false

  /** Listens from now on, before there is a connection. */
  fun listen() {
    if (!module.requestStartRecording()) throw MicrophoneBusy()
  }

  /** 10 ms of the model's voice, on WebRTC's thread for the loudspeaker. */
  fun play(sound: ByteBuffer, rate: Int, channels: Int) {
    if (silent) return
    val view = shorts(sound)
    val piece = ShortArray(view.remaining() / channels) { view.get(it * channels) }
    val out = talk.say(piece, rate)
    synchronized(this) {
      if (closed) return
      val player = player ?: open(rate).also { player = it }
      // Waits until there is room, as WebRTC then does for its own silent sound: both keep the same time.
      player.write(out, 0, out.size)
    }
  }

  private fun open(rate: Int): AudioTrack {
    val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    return AudioTrack.Builder()
      .setAudioAttributes(VOICE_SOUND)
      .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
      .setBufferSizeInBytes(maxOf(least, rate / 1000 * BUFFER_MS * 2))
      .build().apply { play() }
  }

  /** Lets go of the microphone; before the connection is closed. */
  fun stop() = module.requestStopRecording()

  /** After the connection. */
  fun close() {
    synchronized(this) {
      closed = true
      player?.run {
        pause()
        flush()
        release()
      }
      player = null
    }
    module.release()
  }

  private fun shorts(buffer: ByteBuffer) = (buffer.duplicate().clear() as ByteBuffer).order(ByteOrder.nativeOrder()).asShortBuffer()

  private companion object {
    const val VOICE_RATE = 48_000
    const val BUFFER_MS = 60
  }
}

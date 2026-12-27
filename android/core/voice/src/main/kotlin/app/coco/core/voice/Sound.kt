package app.coco.core.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.coco.core.ui.LEVEL_MS
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** What both Coco Dictation and the servers take: mono, 16-bit. */
const val SAMPLE_RATE = 16_000

/** The microphone, in pieces of [LEVEL_MS], while it is collected. Android's permission for it must be there. */
@SuppressLint("MissingPermission")
fun recording(): Flow<ShortArray> = flow {
  val piece = SAMPLE_RATE * LEVEL_MS / 1000
  val least = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
  val record = try {
    AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, piece * 2 * 8))
  } catch (e: IllegalArgumentException) {
    throw IOException("This phone has no microphone", e)
  }
  try {
    if (record.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone can't be used")
    record.startRecording()
    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Another app uses the microphone")
    while (true) {
      currentCoroutineContext().ensureActive()
      val samples = ShortArray(piece)
      val read = record.read(samples, 0, piece)
      if (read < 0) throw IOException("The microphone stopped")
      if (read > 0) emit(if (read == piece) samples else samples.copyOf(read))
    }
  } finally {
    record.release()
  }
}.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

/** How loud [samples] are to the ear, 0 (a quiet room) to 1 (speaking up). */
internal fun loudness(samples: ShortArray): Float {
  if (samples.isEmpty()) return 0f
  val power = samples.sumOf { it.toDouble() * it } / samples.size
  val decibels = 20 * log10(sqrt(power) / Short.MAX_VALUE + 1e-9)
  return ((decibels - QUIET_DB) / (LOUD_DB - QUIET_DB)).toFloat().coerceIn(0f, 1f)
}

private const val QUIET_DB = -50.0
private const val LOUD_DB = -14.0

internal fun bytesOf(samples: ShortArray): ByteArray = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(samples) }.array()

/** All [pieces] as one WAV file. */
internal fun wavOf(pieces: List<ShortArray>): ByteArray {
  val size = pieces.sumOf { it.size } * 2
  val file = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
  file.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
  file.putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
  file.put("data".toByteArray()).putInt(size)
  pieces.forEach { file.put(bytesOf(it)) }
  return file.array()
}

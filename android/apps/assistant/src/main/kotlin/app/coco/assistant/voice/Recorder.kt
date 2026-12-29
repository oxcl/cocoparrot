package app.coco.assistant.voice

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** How much speech a voice is learned from. */
const val SAMPLE_SECONDS = 15

/**
 * Records the user's voice until there are [SAMPLE_SECONDS] of speech, the way a conversation hears it. [onProgress]: how much there is,
 * 0 to 1, after each piece, and how loud that was.
 */
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
suspend fun recordVoice(onProgress: (done: Float, piece: ShortArray) -> Unit): ShortArray = withContext(Dispatchers.IO) {
  val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
  val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, RATE))
  if (recorder.state != AudioRecord.STATE_INITIALIZED) {
    recorder.release()
    throw IOException("The microphone is busy")
  }
  var at = 0L
  val speech = Speech { at }
  val kept = ArrayList<ShortArray>()
  try {
    recorder.startRecording()
    while (kept.size < SAMPLE_SECONDS * 100) {
      coroutineContext.ensureActive()
      val piece = ShortArray(PIECE)
      var n = 0
      while (n < PIECE) {
        val read = recorder.read(piece, n, PIECE - n)
        if (read <= 0) throw IOException("The microphone stopped")
        n += read
      }
      at += 10
      speech.hear(piece)
      // With the short pauses between words.
      if (speech.quiet < 200) kept += piece
      onProgress(kept.size / (SAMPLE_SECONDS * 100f), piece)
    }
  } finally {
    recorder.release()
  }
  kept.join()
}

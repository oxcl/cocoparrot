package app.coco.assistant.call

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** The phone's own speech recognition, in the phone's language. It opens the microphone itself, so nothing else may hold it. */
class Listener(private val context: Context, private val levels: Levels) {
  private class Heard(val text: String?, val error: Int = 0)

  /** Someone is speaking right now. */
  @Volatile var hearing = false
    private set

  @Volatile private var recognizer: SpeechRecognizer? = null

  /** Takes what was said so far, without waiting for the pause. On the main thread. */
  fun finish() {
    if (hearing) recognizer?.stopListening()
  }

  /** Waits until something is said and returns it. Doesn't listen while [muted]. */
  @OptIn(ExperimentalCoroutinesApi::class)
  suspend fun hear(muted: Flow<Boolean>): String = withContext(Dispatchers.Main) {
    check(SpeechRecognizer.isRecognitionAvailable(context)) { "This phone has no speech recognition" }
    muted.distinctUntilChanged().mapLatest { if (it) awaitCancellation() else words() }.first()
  }

  private suspend fun words(): String {
    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
    this.recognizer = recognizer
    try {
      var failures = 0
      while (true) {
        val heard = once(recognizer)
        if (!heard.text.isNullOrBlank()) return heard.text
        when (heard.error) {
          // Nobody spoke, or it wasn't understood.
          0, SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> failures = 0
          else -> check(++failures < 3) { "Speech recognition failed: ${heard.error}" }
        }
        delay(200)
      }
    } finally {
      hearing = false
      levels.user = 0f
      this.recognizer = null
      recognizer.destroy()
    }
  }

  private suspend fun once(recognizer: SpeechRecognizer): Heard = suspendCancellableCoroutine { waiting ->
    fun done(heard: Heard) {
      hearing = false
      levels.user = 0f
      if (waiting.isActive) waiting.resume(heard)
    }
    recognizer.setRecognitionListener(object : RecognitionListener {
      override fun onResults(results: Bundle?) = done(Heard(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()))
      override fun onError(error: Int) = done(Heard(null, error))
      override fun onBeginningOfSpeech() {
        hearing = true
      }
      override fun onRmsChanged(db: Float) {
        levels.user = ((db + 2) / 12).coerceIn(0f, 1f)
      }
      override fun onReadyForSpeech(params: Bundle?) = Unit
      override fun onBufferReceived(buffer: ByteArray?) = Unit
      override fun onEndOfSpeech() = Unit
      override fun onPartialResults(results: Bundle?) = Unit
      override fun onEvent(type: Int, params: Bundle?) = Unit
    })
    recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
  }
}

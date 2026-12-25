package app.coco.assistant.call

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** The phone's own voice, as chosen in its settings. */
class Speaker(context: Context) {
  private val ready = CompletableDeferred<Boolean>()
  private val speech = TextToSpeech(context.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
  @Volatile private var finished = CompletableDeferred<Unit>()

  /** Says [text] and returns when it is over. False when the phone has no voice for the [language]. */
  suspend fun say(text: String, language: String?): Boolean {
    if (withTimeoutOrNull(5_000) { ready.await() } != true) return false
    val wanted = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
    // The phone's own choice of voice stays when it speaks the language.
    if (speech.voice?.locale?.language != wanted.language && speech.setLanguage(wanted) < TextToSpeech.LANG_AVAILABLE) return false
    // On the way of a phone call, so that the echo canceller knows it.
    speech.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    val done = CompletableDeferred<Unit>().also { finished = it }
    speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
      override fun onStart(id: String?) = Unit
      override fun onDone(id: String?) = over()
      override fun onStop(id: String?, interrupted: Boolean) = over()
      override fun onError(id: String?, code: Int) = over()
      @Deprecated("Replaced by the one with a code") override fun onError(id: String?) = over()
      private fun over() {
        done.complete(Unit)
      }
    })
    if (speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer") != TextToSpeech.SUCCESS) return false
    done.await()
    return true
  }

  fun stop() {
    speech.stop()
    finished.complete(Unit)
  }

  fun close() = speech.shutdown()
}

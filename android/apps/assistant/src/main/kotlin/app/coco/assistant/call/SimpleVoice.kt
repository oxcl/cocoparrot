package app.coco.assistant.call

import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Role
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/**
 * Talking without the voice model: one listens until a pause, the server writes it down and answers, and the phone reads the
 * answer aloud. If the server can't write it down, the phone's own [listener] does from then on. It takes turns, so it doesn't listen while it thinks or speaks; [interrupt] ends its speaking.
 */
class SimpleVoice(
  private val sound: VoiceAudio,
  private val speaker: Speaker,
  private val listener: Listener,
  private val muted: Flow<Boolean>,
  private val levels: Levels,
  /** Sends a recording, or the text of what was said, and hands on what is told about it. */
  private val ask: suspend (recording: ByteArray?, text: String?, onEvent: (CallEvent) -> Unit) -> Unit,
  private val show: (Simple.Step, Simple.Note?) -> Unit,
) {
  @Volatile private var listening = true
  private val ears = Utterances()
  @Volatile private var finishing = false

  /** Someone is speaking right now. */
  val hearing get() = listening && (ears.hearing || listener.hearing)

  /** Runs until an [ask] fails (which its events tell) or it is cancelled. */
  suspend fun run() {
    val recordings = Channel<ByteArray>(Channel.CONFLATED)
    var heard = true
    sound.divert { piece, rate ->
      if (listening != heard) ears.forget()
      heard = listening
      if (heard) (ears.hear(piece) ?: if (finishing) ears.finish() else null)?.let {
        listening = false
        recordings.trySend(wav(it, rate))
      }
      finishing = false
    }
    var note: Simple.Note? = null
    var byItself = false
    while (true) {
      show(Simple.Step.Listening, note)
      val recording = if (byItself) null else recordings.receive()
      val text = if (byItself) listener.hear(muted) else null
      show(Simple.Step.Thinking, null)
      var answer: CallEvent.Said? = null
      var failed = false
      var unwritten = false
      ask(recording, text) { event ->
        if (event is CallEvent.Said && event.role == Role.Assistant) answer = event
        if (event is CallEvent.Failed) if (event.reason == CallEvent.Reason.Dictation) unwritten = true else failed = true
      }
      if (failed) return
      if (unwritten) {
        byItself = true
        ears.forget()
        sound.stop() // the phone's recognition needs the microphone for itself
      }
      note = when {
        unwritten -> Simple.Note.Again
        answer?.let { !speak(it) } == true -> Simple.Note.NoVoice
        else -> null
      }
      listening = true
    }
  }

  /** The user has finished, whatever else is to be heard. */
  fun finish() {
    finishing = true
    listener.finish()
  }

  fun interrupt() = speaker.stop()

  private suspend fun speak(answer: CallEvent.Said): Boolean = coroutineScope {
    show(Simple.Step.Speaking, null)
    val waves = launch {
      // The phone doesn't tell how loud its voice is.
      var t = 0f
      while (true) {
        levels.coco = 0.3f + 0.4f * abs(sin(t) * sin(0.37f * t))
        t += 0.35f
        delay(50)
      }
    }
    try {
      speaker.say(answer.text, answer.language).also { if (it) delay(250) } // the room's echo
    } finally {
      waves.cancel()
      levels.coco = 0f
    }
  }
}

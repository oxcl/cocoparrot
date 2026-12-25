package app.coco.assistant.call

import app.coco.assistant.data.CallEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/** What Coco says, sentence after sentence, as they come. */
class Speech(
  /** Reads a text in a language aloud, until the end or until it is [hush]ed; false if there is no voice for that. */
  private val say: suspend (text: String, language: String?) -> Boolean,
  private val hush: () -> Unit,
  private val levels: Levels,
  private val onSpeaking: (Boolean) -> Unit,
  private val onNoVoice: () -> Unit,
) {
  private val waiting = Channel<CallEvent.Speaking>(Channel.UNLIMITED)

  fun add(sentence: CallEvent.Speaking) {
    waiting.trySend(sentence)
  }

  /** Says nothing more of what there is until now. */
  fun stop() {
    while (waiting.tryReceive().isSuccess) Unit
    hush()
  }

  suspend fun run() {
    for (first in waiting) {
      onSpeaking(true)
      try {
        var sentence: CallEvent.Speaking? = first
        while (sentence != null) {
          if (!aloud(sentence)) onNoVoice()
          sentence = waiting.tryReceive().getOrNull()
        }
        delay(ECHO_MS)
      } finally {
        onSpeaking(false)
      }
    }
  }

  private suspend fun aloud(sentence: CallEvent.Speaking) = coroutineScope {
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
      say(sentence.text, sentence.language)
    } finally {
      waves.cancel()
      levels.coco = 0f
    }
  }

  private companion object {
    /** How long a room still sounds. */
    const val ECHO_MS = 250L
  }
}

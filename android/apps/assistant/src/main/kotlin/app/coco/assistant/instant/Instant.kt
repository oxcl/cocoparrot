package app.coco.assistant.instant

import android.util.Log
import app.coco.assistant.call.loudness
import app.coco.assistant.data.Action
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.vosk.Recognizer

/** Listens beside the call and recognises commands on the phone itself, without a connection and before the voice has heard them. */
class Instant(private val models: SpeechModels, private val apps: () -> List<String>, private val learned: () -> Map<String, Action>) {
  private class Piece(val samples: ShortArray, val rate: Int)

  // What is said while the models load waits here.
  private val pieces = Language.entries.associateWith { Channel<Piece>(WAITING, BufferOverflow.DROP_OLDEST) }

  /** On the recorder's thread: 10 ms of sound. */
  fun hear(samples: ShortArray, rate: Int) {
    val piece = Piece(samples.copyOf(), rate)
    pieces.values.forEach { it.trySend(piece) }
  }

  /** Runs until it is cancelled, and tells what is to be done. Does nothing without the models. */
  suspend fun run(onCommand: (Action) -> Unit) = coroutineScope {
    val installed = withContext(Dispatchers.IO) { apps() }
    for (language in Language.entries) launch(Dispatchers.Default) {
      try {
        listen(language, Commands.of(language, installed, learned()), onCommand)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "No instant commands in $language", e) // the server still understands them
      } catch (e: LinkageError) {
        Log.w("Coco", "The recogniser doesn't run on this phone", e)
      }
    }
  }

  private suspend fun listen(language: Language, commands: Map<String, Action>, onCommand: (Action) -> Unit) {
    val model = models.load(language) ?: return
    val spotter = Spotter(commands.keys)
    // As it is: the model doesn't read \u escapes.
    val grammar = JsonArray((commands.keys + Commands.others(language) + "[unk]").distinct().map(::JsonPrimitive)).toString()
    var recognizer: Recognizer? = null
    try {
      var sound = ShortArray(0)
      for (piece in pieces.getValue(language)) {
        val ears = recognizer ?: Recognizer(model, piece.rate.toFloat(), grammar).also { recognizer = it }
        sound += piece.samples
        if (sound.size < piece.rate * Spotter.PIECE_MS / 1000) continue
        val ended = ears.acceptWaveForm(sound, sound.size)
        val heard = spotter.hear(wordsIn(if (ended) ears.result else ears.partialResult), loudness(sound))
        sound = ShortArray(0)
        if (ended) spotter.forget()
        if (heard != null) {
          ears.reset()
          onCommand(commands.getValue(heard))
        }
      }
    } finally {
      recognizer?.close()
    }
  }

  private companion object {
    /** 20 seconds. */
    const val WAITING = 2_000
  }
}

/** From `{"partial": "turn on"}` or `{"text": "turn on"}`, which is all it answers. */
internal fun wordsIn(answer: String) = answer.substringAfter(':', "").substringAfter('"', "").substringBeforeLast('"', "").trim()

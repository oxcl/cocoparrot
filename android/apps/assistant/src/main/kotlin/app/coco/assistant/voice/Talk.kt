package app.coco.assistant.voice

import java.util.concurrent.Executor
import kotlin.math.log10

/** Something said, by the user or somebody near them ([stranger]), or by the assistant. [heard]: what of it was heard, if it was interrupted. */
data class Line(val mine: Boolean, val said: String, val heard: String? = null, val stranger: Boolean = false, val live: Boolean = true)

/** How loud each side is right now, 0 to 1, for the picture on the card. */
class Levels {
  @Volatile var user = 0f
  @Volatile var assistant = 0f
}

/** From a quiet room to a loud voice, 0 to 1. */
fun levelOf(piece: ShortArray) = ((20 * log10(loud(piece) / 32768 + 1e-6) + 52) / 36).toFloat().coerceIn(0f, 1f)

/**
 * One conversation, between the phone's sound and the model: what the model gets to hear of the microphone, what sounds of its voice,
 * and what was said. The recorder, the loudspeaker and the network call it from threads of their own; [onLines] and [onCut] are
 * called on them and must not wait.
 *
 * [recognise]: how alike the user's a voice is, if theirs is known; done by [worker]. [onCut]: the user interrupted the model, and
 * heard only that of its answer.
 */
class Talk(
  private val clock: () -> Long,
  private val levels: Levels,
  recognise: ((ShortArray) -> Heard)?,
  worker: Executor,
  private val onLines: (List<Line>) -> Unit,
  private val onCut: (String) -> Unit,
) {
  private class Current(var at: Int, var line: Line) {
    /** What was written, and when. */
    val pieces = ArrayList<Pair<Long, String>>()
    var sounded = false
  }

  private val speech = Speech(clock)
  private val ear = Ear()
  private val mouth = Mouth(clock)
  private var pausedAt = 0L
  private val guard = Guard(
    clock, speech,
    object : Voice by mouth {
      override fun pause() {
        pausedAt = clock()
        mouth.pause()
      }
    },
    recognise?.let { compare ->
      { sound, then ->
        worker.execute {
          val heard = runCatching { compare(sound) }.getOrNull()
          synchronized(this) { then(heard) }
        }
      }
    },
    send = ear::send,
    onInterrupted = { cutOff(null) },
    onStranger = { stranger = true },
  )

  private val lines = ArrayList<Line>()
  private var user: Current? = null
  private var assistant: Current? = null

  /** Whether somebody else speaks. */
  private var stranger = false

  /** So many pieces until the model takes what it is given. */
  private var settling = Int.MAX_VALUE
  private var muted = false

  /** For how long nobody has said anything, in ms. */
  val quiet: Long @Synchronized get() = if (mouth.saying != null) 0 else speech.quiet

  @Synchronized fun mute(on: Boolean) {
    muted = on
  }

  /** The model listens from now on. What was said before is made up for. */
  @Synchronized fun connected() {
    if (settling > SETTLE_PIECES) settling = SETTLE_PIECES
  }

  /** Every 10 ms of the microphone. Gives back what the model gets instead. */
  @Synchronized fun hear(sound: ShortArray): ShortArray {
    val piece = if (muted) ShortArray(sound.size) else sound
    levels.user = levelOf(piece)
    speech.hear(piece)
    guard.hear(piece)
    if (settling == Int.MAX_VALUE) return ShortArray(piece.size)
    if (settling > 0) {
      settling--
      return ShortArray(piece.size)
    }
    return ear.take(piece.size)
  }

  /** Every 10 ms of the model's voice. Gives back what is to sound instead. */
  @Synchronized fun say(piece: ShortArray, rate: Int): ShortArray = mouth.say(piece, rate, ::begins).also { levels.assistant = levelOf(it) }

  /** A piece of what is being said was written down. */
  @Synchronized fun wrote(mine: Boolean, text: String) {
    if (text.isEmpty()) return
    val now = current(mine)
    now.pieces += clock() to text
    put(now, now.line.copy(said = (now.line.said + text).trimStart()))
    if (mine && text.isNotBlank()) guard.wrote()
  }

  /** A turn is over, and this is the [whole] of it. */
  @Synchronized fun finished(mine: Boolean, whole: String) {
    val now = (if (mine) user else assistant) ?: if (whole.isBlank()) return else current(mine)
    put(now, now.line.copy(said = whole.trim().ifEmpty { now.line.said }, live = false, stranger = mine && stranger))
    if (mine) {
      stranger = false
      user = null
    } else assistant = null
  }

  /** Nothing follows any more. */
  @Synchronized fun over(): List<Line> {
    user = null
    assistant = null
    levels.user = 0f
    levels.assistant = 0f
    lines.replaceAll { it.copy(live = false) }
    onLines(lines.toList())
    return lines.toList()
  }

  private fun current(mine: Boolean): Current {
    (if (mine) user else assistant)?.let { return it }
    // It can go on with what was interrupted as if it were another answer.
    val line = Line(mine, "", heard = if (!mine && mouth.dropped) "" else null)
    lines += line
    return Current(lines.lastIndex, line).also { if (mine) user = it else assistant = it }
  }

  private fun put(now: Current, line: Line) {
    now.line = line
    lines[now.at] = line
    onLines(lines.toList())
  }

  /** The model's voice begins to be heard. */
  private fun begins() {
    val now = assistant
    // Only an answer that begins now can be meant for somebody else.
    if (now?.sounded != true && !guard.mayAnswer()) return cutOff("")
    now?.sounded = true
  }

  /** What of its answer wasn't heard is over, and it mustn't think that it was. */
  private fun cutOff(heard: String?) {
    mouth.drop()
    // Without a line all of it was written, and there was only a bit left to hear.
    val now = assistant ?: return
    if (now.line.heard != null) return
    val until = heard ?: now.pieces.filter { it.first + WRITTEN_AHEAD_MS <= pausedAt }.joinToString("") { it.second }.trimStart()
    put(now, now.line.copy(heard = until))
    onCut(until)
  }

  private companion object {
    const val SETTLE_PIECES = 10

    /** The model writes what it says so much earlier than that is heard. */
    const val WRITTEN_AHEAD_MS = 600L
  }
}

package app.coco.assistant.voice

import kotlin.math.max

/** What the assistant is saying, and how it is stopped ([Mouth]). */
interface Voice {
  val saying: Said?
  val paused: Boolean
  fun pause()
  fun goOn()
}

/**
 * Stands between the microphone and a model that hears everything: it gets silence while only it speaks itself, hears the user
 * clearly as soon as they speak into it, and doesn't hear other people for longer than it takes to know their voice.
 *
 * [recognise] tells how alike the user's a voice is, on another thread, and hands that back on the one everything here runs on;
 * null when the user's voice isn't known: then everybody counts as the user. [send]: to the model.
 */
class Guard(
  private val clock: () -> Long,
  private val speech: Speech,
  private val voice: Voice,
  private val recognise: ((sound: ShortArray, then: (Heard?) -> Unit) -> Unit)?,
  private val send: (List<ShortArray>) -> Unit,
  private val onInterrupted: () -> Unit,
  private val onStranger: () -> Unit,
) {
  /** The last pieces of what is being said. A new list for each breath. */
  private var breath = ArrayDeque<ShortArray>()

  /** How many of the next pieces are from after the pause. */
  private var clean = Int.MAX_VALUE

  /** How many pieces with speech are in it, and how many since the voice was found out. */
  private var spoken = 0
  private var fresh = 0
  private var heard: Heard? = null
  private var asking = false

  /** Whether what is said is kept from the model, and what that was, in case it is the user. */
  private var shut = false
  private val held = ArrayDeque<ShortArray>()

  /** Whether it was begun while the model spoke, which distorts it. */
  private var over = false

  /** When somebody else spoke last. */
  private var stranger: Long? = null

  /** When somebody else spoke into it last. */
  private var disturbed: Long? = null

  /** Whether the user said something that has no answer yet, now and before this breath. */
  private var asked = false
  private var before = false

  /** When somebody spoke into it last, and whether words were written down since. */
  private var into: Long? = null
  private var words = false

  private val hearing = Into(object : Into.Events {
    override val quiet get() = speech.quiet
    override val saying get() = voice.saying
    override val paused get() = voice.paused
    override val user get() = heard
    override val words get() = this@Guard.words

    override fun spokenInto() {
      this@Guard.words = false
      into = clock()
      begin()
      over = true
      voice.pause()
    }

    override fun somebody(since: Int) {
      clean = max(1, since - DISTORTED_PIECES)
    }

    override fun interrupted() = stopped()

    override fun nobody() = if (spoken >= WORD_PIECES && !shut) stopped() else voice.goOn()
  })

  /** Every piece of 10 ms, after [speech] has heard it. */
  fun hear(piece: ShortArray) {
    val pieces = hearing.hear(piece) ?: return send(listOf(ShortArray(piece.size)))
    if (speech.quiet > RESTED_MS && breath.isNotEmpty() && !voice.paused) begin()
    val now = pieces.takeLast(clean)
    clean = Int.MAX_VALUE
    breath.addAll(now)
    while (breath.size > LATEST_PIECES) breath.removeFirst()
    if (speech.quiet < PAUSE_MS) {
      spoken += now.size
      fresh += now.size
      if (!shut) asked = true
    }
    find()
    if (!shut) return send(pieces)
    held.addAll(pieces)
    while (held.size > HELD_PIECES) held.removeFirst()
    send(listOf(ShortArray(piece.size)))
  }

  /** The model begins to speak: false if that can only be an answer to somebody else. */
  fun mayAnswer(): Boolean {
    val may = asked || !wary
    asked = false
    before = false
    return may
  }

  /** The model wrote down words of the user. */
  fun wrote() {
    words = true
    if (!shut && voice.saying != null && into.let { it != null && clock() - it < WRITTEN_MS }) stopped()
  }

  private val wary get() = stranger.let { it != null && clock() - it < WARY_MS }

  private fun begin() {
    listen()
    heard = null
    over = false
    held.clear()
    before = asked
    shut = recognise != null && (wary || disturbed.let { it != null && clock() - it < DISTURBED_MS })
  }

  private fun listen() {
    breath = ArrayDeque()
    spoken = 0
    fresh = 0
  }

  private fun stopped() {
    into = null
    asked = true
    // What was spoken into it is distorted: from here on the voice is clear.
    listen()
    shut = false
    onInterrupted()
  }

  private fun find() {
    if (asking || fresh < (if (speech.quiet < PAUSE_MS) FRESH_PIECES else FEWEST_PIECES)) return
    val recognise = recognise
    if (recognise == null) {
      heard = Heard(spoken / 100.0, 1.0)
      return
    }
    val mine = breath
    fresh = 0
    asking = true
    recognise(mine.toList().join()) {
      asking = false
      if (it != null && mine === breath) know(it)
    }
  }

  private fun know(now: Heard) {
    heard = now
    val whose = whose(now)
    if (whose == Whose.You || (whose == Whose.MaybeYou && now.alikeness >= ALIKE - UNSURE)) {
      if (whose == Whose.You) stranger = null
      if (!shut) return
      shut = false
      asked = true
      send(held.toList())
      held.clear()
    } else if (whose == Whose.SomeoneElse || (shut && now.seconds >= AGAIN_SECONDS && now.alikeness < OTHER)) {
      // A distorted voice can be the user's after all: that keeps out only this breath, and the rest of what they are saying.
      if (over) disturbed = clock() else stranger = clock()
      shut = true
      held.clear()
      asked = before
      voice.goOn()
      onStranger()
    }
  }

  // Pieces are 10 ms.
  private companion object {
    /** After so much silence it is another breath, perhaps of somebody else. */
    const val RESTED_MS = 1500L
    const val PAUSE_MS = 100L

    /** The voice is told from the last pieces, again after so many with speech, or at a pause after fewer. */
    const val LATEST_PIECES = 250
    const val FRESH_PIECES = 60
    const val FEWEST_PIECES = 12

    /** While it still sounds, the phone distorts the voice of whoever speaks into it: that much after the pause is left out too. */
    const val DISTORTED_PIECES = 20

    /** A word that short doesn't tell whose it is. This much of it after the pause is enough. */
    const val WORD_PIECES = 15

    /** While somebody else has been speaking, so much tells that it is them again. */
    const val AGAIN_SECONDS = 0.5
    const val OTHER = 0.05

    /** Words that are written down so soon after somebody spoke into it are what they said. */
    const val WRITTEN_MS = 4000L

    /** For so long after somebody else spoke, nothing passes before it is known that it is the user. So many pieces are kept for then. */
    const val WARY_MS = 15_000L
    const val HELD_PIECES = 200

    /** The same after somebody else spoke into it. */
    const val DISTURBED_MS = 3000L
  }
}

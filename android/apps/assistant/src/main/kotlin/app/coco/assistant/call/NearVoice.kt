package app.coco.assistant.call

import kotlin.math.log10

/**
 * Lets only the voice close to the phone through and makes the rest silence. The voice model answers when it hears a pause,
 * and in a crowd there is none; it also mixes up what others say with what the user does.
 *
 * It goes by loudness: someone who talks into the phone stands out from the room. It can't tell apart voices that are equally
 * loud. Tuned with recorded voices in a made-up crowd (`docs/assistant/API.md`). Works on 10 ms pieces, which it delays by
 * [LOOK_AHEAD], so that a word's soft beginning isn't cut off.
 */
class NearVoice {
  private val waiting = ArrayDeque<ShortArray>()

  /**
   * The last five seconds' loudness, to know how loud the room is. It begins as if it had been quiet for a while: someone who
   * talks at once would otherwise be taken for the room.
   */
  private val recent = ArrayDeque(List(200) { -60f })
  private var level = -90f
  private var voice = Float.NaN
  private var loudFor = 0
  private var openFor = 0
  private var gain = 0f

  /** Puts what may be heard in the place of [piece]. */
  fun pass(piece: ShortArray) {
    val db = 20 * log10(loudness(piece) / 32768f + 1e-5f)
    level += (db - level) * if (db > level) 0.5f else 0.15f
    recent += level
    if (recent.size > ROOM) recent.removeFirst()
    val room = recent.sorted()[recent.size / 5]
    // The user's own usual loudness counts too, but never so much that a user who got quieter is shut out.
    val near = if (voice.isNaN()) -90f else minOf(voice - 10, room + 15)
    val begins = level > maxOf(room + 7, -52f, near)
    val goesOn = level > maxOf(room + 5, -55f, near - 4)
    loudFor = if (begins) loudFor + 1 else 0
    if (loudFor >= 5 || (openFor > 0 && goesOn)) openFor = HOLD else if (openFor > 0) openFor--
    if (loudFor >= 15) voice = if (voice.isNaN()) level else voice + (level - voice) * if (level > voice) 0.05f else 0.01f

    val from = gain
    gain = if (openFor > 0) minOf(1f, gain + 0.34f) else maxOf(0f, gain - 0.34f)
    waiting += piece.copyOf()
    if (waiting.size <= LOOK_AHEAD) return piece.fill(0)
    val sound = waiting.removeFirst()
    for (i in piece.indices) piece[i] = (sound[i] * (from + (gain - from) * i / piece.size)).toInt().toShort()
  }

  private companion object {
    const val LOOK_AHEAD = 8
    const val HOLD = 40
    const val ROOM = 500
  }
}

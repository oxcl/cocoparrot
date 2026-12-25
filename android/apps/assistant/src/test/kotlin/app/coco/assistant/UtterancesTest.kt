package app.coco.assistant

import app.coco.assistant.call.Utterances
import app.coco.assistant.call.wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class UtterancesTest {
  private val size = 480
  private fun noise(strength: Int) = ShortArray(size) { ((it * 7919 % 201 - 100) * strength / 100).toShort() }
  private val voice = ShortArray(size) { (4_000 * sin(2 * PI * 200 * it / 48_000)).toInt().toShort() }

  /** The lengths, in pieces, of what is found in [sounds]. */
  private fun found(vararg sounds: Pair<Int, ShortArray>): List<Int> {
    val ears = Utterances()
    return sounds.flatMap { (times, piece) -> List(times) { piece } }.mapNotNull { ears.hear(it)?.size?.div(size) }
  }

  @Test fun `a sentence ends at a pause, with a little of the time before it`() {
    val lengths = found(200 to noise(30), 60 to voice, 30 to noise(30), 60 to voice, 100 to noise(30))
    assertEquals(1, lengths.size)
    assertTrue("$lengths", lengths[0] in 230..275) // 150 of it said, 80 of pause and up to 40 before
  }

  @Test fun `words said the moment it opens are whole`() = assertEquals(listOf(180), found(100 to voice, 80 to noise(30)))

  @Test fun `a noisy room and a click are not words`() {
    assertEquals(emptyList<Int>(), found(500 to noise(400), 4 to voice, 300 to noise(400)))
    assertEquals(1, found(500 to noise(200), 100 to voice, 100 to noise(200)).size)
  }

  @Test fun `forgetting drops what was begun`() {
    val ears = Utterances()
    repeat(50) { ears.hear(voice) }
    ears.forget()
    repeat(200) { assertNull(ears.hear(noise(20))) }
  }

  @Test fun `a recording becomes a 16 kHz file`() {
    val file = ByteBuffer.wrap(wav(ShortArray(4_800) { 3_000 }, 48_000)).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(44 + 1_600 * 2, file.capacity())
    assertEquals(16_000, file.getInt(24))
    assertEquals(3_200, file.getInt(40))
    assertEquals(3_000, file.getShort(44).toInt())
    assertEquals(44_100, ByteBuffer.wrap(wav(ShortArray(10), 44_100)).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
  }
}

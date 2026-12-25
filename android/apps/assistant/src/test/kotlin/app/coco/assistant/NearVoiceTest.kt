package app.coco.assistant

import app.coco.assistant.call.NearVoice
import app.coco.assistant.call.Utterances
import app.coco.assistant.call.loudness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class NearVoiceTest {
  private val size = 480
  private fun tone(strength: Int, hz: Int) = ShortArray(size) { (strength * sin(2 * PI * hz * it / 48_000)).toInt().toShort() }
  private val crowd = List(7) { tone(600 + 150 * it, 300) } // rises and falls, like talk

  /** How loud each piece is after passing [sounds] over the crowd (or a quiet room). */
  private fun passed(near: NearVoice, times: Int, voice: Int, crowded: Boolean = true) = List(times) { t ->
    val room = if (crowded) crowd[t % 7] else tone(10, 300)
    val piece = tone(voice, 200).also { for (i in it.indices) it[i] = (it[i] + room[i]).toShort() }
    near.pass(piece)
    loudness(piece)
  }

  @Test fun `a voice close by stands out from the crowd, and its end is silence`() {
    val near = NearVoice()
    assertTrue(passed(near, 600, 0).drop(500).all { it == 0f })
    val said = passed(near, 200, 6_000)
    assertTrue("${said.count { it > 3_000 }}", said.count { it > 3_000 } >= 190) // but for the delay
    assertTrue(passed(near, 200, 0).drop(100).all { it == 0f })
  }

  @Test fun `the first word in a quiet room isn't cut`() {
    val said = passed(NearVoice(), 100, 3_000, crowded = false)
    assertTrue(said.drop(9).all { it > 1_500 })
  }

  @Test fun `what was said so far can be taken without a pause`() {
    val ears = Utterances()
    assertEquals(null, ears.finish())
    repeat(50) { ears.hear(tone(4_000, 200)) }
    assertNotNull(ears.finish())
    assertEquals(null, ears.finish())
  }
}

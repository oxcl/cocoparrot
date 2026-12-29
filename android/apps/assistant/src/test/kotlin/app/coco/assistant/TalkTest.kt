package app.coco.assistant

import app.coco.assistant.voice.Heard
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.Line
import app.coco.assistant.voice.PIECE
import app.coco.assistant.voice.Talk
import app.coco.assistant.voice.loud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** A conversation in made-up sounds, 10 ms at a time. */
class TalkTest {
  private var time = 0L
  private var lines = emptyList<Line>()
  private val cuts = ArrayList<String>()
  private var alikeness = 0.8
  private val noise = Random(1)

  /** What the model got, and what sounded, in the last [pass]. */
  private var got = 0.0
  private var sounded = 0.0

  private fun talk(known: Boolean = true) = Talk(
    { time }, Levels(), if (known) { sound -> Heard(sound.size / 16_000.0, alikeness) } else null, { it.run() },
    onLines = { lines = it }, onCut = { cuts += it },
  ).apply {
    connected()
    pass(500)
  }

  private fun voice(loudness: Int) = ShortArray(PIECE) { (noise.nextGaussian() * loudness).toInt().coerceIn(-32000, 32000).toShort() }
  private fun his(on: Boolean) = ShortArray(240) { i -> if (on) (sin(2 * PI * 200 * (time * 24 + i) / 24_000) * 8000).toInt().toShort() else 0 }

  private fun Talk.pass(ms: Int, user: Int = 0, assistant: Boolean = false) {
    got = 0.0
    sounded = 0.0
    repeat(ms / 10) {
      time += 10
      sounded = loud(say(his(assistant), 24_000))
      got = loud(hear(voice(if (user > 0) user else 10)))
    }
  }

  @Test fun `the model hears the user, and only silence while it speaks itself`() = talk().run {
    pass(1000, user = 2000)
    assertTrue(got > 1000)
    wrote(true, " Hello")
    finished(true, " Hello")
    pass(500)
    wrote(false, " Hi")
    pass(1000, assistant = true)
    assertTrue(sounded > 1000)
    assertEquals(0.0, got, 0.0)
    assertEquals(listOf(Line(true, "Hello", live = false), Line(false, "Hi")), lines)
  }

  @Test fun `the user speaks into it, and it forgets what they didn't hear`() {
    for (known in listOf(true, false)) talk(known).run {
      cuts.clear()
      pass(1000, user = 2000)
      wrote(true, "Hello")
      finished(true, "Hello")
      pass(500)
      wrote(false, "One")
      pass(1500, assistant = true)
      wrote(false, " two three")
      pass(1600, user = 2000, assistant = true)
      assertEquals(listOf("One"), cuts)
      assertEquals(0.0, sounded, 0.0)
      assertTrue(got > 1000)
      finished(false, "One two three")
      assertEquals(Line(false, "One two three", heard = "One", live = false), lines.last())
      // The next answer sounds again.
      pass(1000)
      pass(200, assistant = true)
      assertTrue(sounded > 1000)
    }
  }

  @Test fun `somebody else doesn't stop it`() = talk().run {
    pass(1000, user = 2000)
    wrote(false, "One")
    pass(1000, assistant = true)
    alikeness = -0.1
    pass(2500, user = 2000, assistant = true)
    pass(1500, assistant = true)
    assertEquals(emptyList<String>(), cuts)
    assertTrue(sounded > 1000)
    assertEquals(0.0, got, 0.0)
  }

  @Test fun `a noise doesn't stop it, and nothing of it is lost`() = talk().run {
    wrote(false, "One")
    pass(1000, assistant = true)
    pass(120, user = 3000, assistant = true)
    pass(2500, assistant = true)
    assertEquals(emptyList<String>(), cuts)
    assertTrue(sounded > 1000)
  }

  @Test fun `muted, it hears nothing`() = talk().run {
    mute(true)
    pass(1000, user = 2000)
    assertEquals(0.0, got, 0.0)
  }
}

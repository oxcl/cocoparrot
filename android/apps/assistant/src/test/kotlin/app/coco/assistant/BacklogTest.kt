package app.coco.assistant

import app.coco.assistant.call.Backlog
import app.coco.assistant.call.loudness
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class BacklogTest {
  private val rate = 48_000
  private val size = rate / 100

  /** A voice of [hz]: its tone with one overtone, slowly growing and fading, at sample [from]. */
  private fun voice(from: Int, hz: Int = 180) = ShortArray(size) { i ->
    val t = 2 * PI * hz * (from + i) / rate
    ((6_000 * sin(t) + 2_000 * sin(2 * t)) * (1 + 0.3 * sin(t / 143))).toInt().toShort()
  }
  private fun silence(seed: Int = 0) = ShortArray(size) { i -> ((i * 7 + seed) % 21 - 10).toShort() }

  /** Sends [live] pieces until the live sound passes through; how many came out before that. */
  private fun Backlog.drain(out: MutableList<Short>, live: (Int) -> ShortArray): Int {
    for (n in 0 until 2_000) {
      val piece = live(n)
      val sent = piece.copyOf()
      pass(sent, sending = true)
      if (sent.contentEquals(piece)) return n
      out += sent.toList()
    }
    error("never caught up")
  }

  @Test fun `live sound is untouched when nothing waits`() {
    val b = Backlog(rate)
    val sent = voice(0)
    b.pass(sent, sending = true)
    assertArrayEquals(voice(0), sent)
  }

  @Test fun `what was said before connecting is sent, faster and without the silence around it`() {
    val b = Backlog(rate)
    repeat(100) { b.pass(silence(it), sending = false) }
    repeat(100) { b.pass(voice(it * size), sending = false) }
    repeat(100) { b.pass(silence(it), sending = false) }
    val out = mutableListOf<Short>()
    val pieces = b.drain(out) { silence(it) }
    // 3 s waited: 1 s of voice and at most 0.25 s of silence around it, at one and a half times the speed.
    assertTrue("$pieces", pieces in 65..95)
    val voiced = out.chunked(size).filter { loudness(it.toShortArray()) > 1_000 }.flatten()
    assertTrue("${voiced.size}", voiced.size in (rate * 0.6).toInt()..(rate * 0.75).toInt())
    assertEquals(180.0, pitch(voiced), 8.0)
    // No clicks: no step is larger than the voice's own.
    val own = (0 until 100).flatMap { voice(it * size).toList() }.zipWithNext { x, y -> abs(x - y) }.max()
    assertTrue(voiced.zipWithNext { x, y -> abs(x - y) }.max() <= own * 1.4)
  }

  @Test fun `someone who keeps talking is caught up with, and nothing they say now is lost`() {
    val b = Backlog(rate)
    repeat(200) { b.pass(voice(it * size), sending = false) }
    val out = mutableListOf<Short>()
    // They go on for 5 s and pause.
    val pieces = b.drain(out) { if (it < 500) voice((200 + it) * size) else silence(it) }
    assertTrue("$pieces", pieces in 500..530)
    assertEquals(180.0, pitch(out.take(rate * 4)), 3.0)
  }

  @Test fun `silence alone isn't sent`() {
    val b = Backlog(rate)
    repeat(200) { b.pass(silence(it), sending = false) }
    assertEquals(0, b.drain(mutableListOf()) { silence(it) })
  }

  private fun pitch(samples: List<Short>) = samples.zipWithNext().count { (x, y) -> x < 0 && y >= 0 } * rate.toDouble() / samples.size
}

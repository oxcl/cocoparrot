package app.coco.assistant

import app.coco.assistant.quick.Mel
import app.coco.assistant.quick.QuickEar
import app.coco.assistant.quick.Reader
import app.coco.assistant.quick.Side
import app.coco.assistant.quick.flashlight
import app.coco.assistant.voice.PIECE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.concurrent.thread

class QuickTest {
  @Test fun hearsTheFlashlight() {
    assertEquals(true, flashlight("Turn on the flashlight."))
    assertEquals(true, flashlight("turn the flash light on"))
    assertEquals(false, flashlight("Hey, turn off the torch"))
    assertEquals(null, flashlight("Turn on the"))
    assertEquals(null, flashlight("Don't turn on the flashlight"))
    assertEquals(null, flashlight("Yesterday I had to go on without a flashlight for an hour"))
  }

  @Test fun onlyWordsCountAsNews() {
    val side = Side().wrote("", 100).wrote("Hey", 200).wrote("Hey how", 300).wrote("Hey, how?", 900)
    assertEquals(Side("Hey, how?", first = 200, last = 300), side)
  }

  @Test fun writesDownWhatWasSaidWhileItLoaded() {
    val said = Collections.synchronizedList(ArrayList<String>())
    val ear = QuickEar(said::add)
    fun sound(loud: Boolean, ms: Int) = repeat(ms / 10) { ear.hear(ShortArray(PIECE) { i -> if (loud) (if (i % 8 < 4) 6000 else -6000).toShort() else 0 }) }
    // Two sentences, and the knock of a finger, before anything is loaded.
    sound(false, 500); sound(true, 40); sound(false, 900); sound(true, 800); sound(false, 1000); sound(true, 300)
    val reader = object : Reader {
      override fun sound() = Mel(FloatArray(80 * 257), FloatArray(400))
      override fun read(sound: Mel) = "${sound.frames / 50}"
      override fun close() = Unit
    }
    val running = thread { try { ear.run(reader) } catch (_: InterruptedException) { } }
    val until = System.currentTimeMillis() + 5_000
    while (said.size < 2 && System.currentTimeMillis() < until) Thread.sleep(10)
    running.interrupt()
    running.join()
    // The first whole, with the pause after it (1.7 s), the second as far as it has come.
    assertTrue("$said", said == listOf("3", "3 1"))
  }
}

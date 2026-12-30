package app.coco.assistant

import app.coco.assistant.quick.QuickEar
import app.coco.assistant.quick.Side
import app.coco.assistant.quick.flashlight
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
    val said = LinkedBlockingQueue<String>()
    val ear = QuickEar(said::put)
    ear.hear(shortArrayOf(1, 2))
    ear.hear(shortArrayOf(3))
    var all = ""
    val running = thread { try { ear.run { sound -> all += sound.joinToString(""); all } } catch (_: InterruptedException) { } }
    assertEquals("123", said.poll(5, TimeUnit.SECONDS))
    ear.hear(shortArrayOf(4))
    assertEquals("1234", said.poll(5, TimeUnit.SECONDS))
    running.interrupt()
    running.join()
  }
}

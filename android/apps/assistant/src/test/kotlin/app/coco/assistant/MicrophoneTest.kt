package app.coco.assistant

import android.media.AudioRecord
import app.coco.assistant.call.Levels
import app.coco.assistant.call.Microphone
import app.coco.assistant.call.RATE
import app.coco.assistant.call.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MicrophoneTest {
  private val size = RATE / 100
  private val voice = ShortArray(size) { (4_000 * sin(2 * PI * 200 * it / RATE)).toInt().toShort() }
  private val quiet = ShortArray(size)

  /** The phone's sound: [pieces], and then [after] of it is read forever. */
  private fun sound(pieces: List<ShortArray>, after: Int) {
    var at = 0
    ShadowAudioRecord.setSourceProvider { _: AudioRecord? ->
      object : ShadowAudioRecord.AudioRecordSource {
        override fun readInShortArray(to: ShortArray, offset: Int, count: Int, blocking: Boolean): Int {
          Thread.sleep(1)
          val piece = pieces.getOrNull(at++) ?: return after.also { if (it > 0) quiet.copyInto(to, offset) }
          piece.copyInto(to, offset)
          return size
        }
      }
    }
  }

  @Test fun `sends each sentence by itself, and nothing while it is muted`() {
    sound(List(50) { quiet } + List(60) { voice } + List(100) { quiet } + List(80) { voice } + List(100) { quiet }, after = size)
    val said = LinkedBlockingQueue<Recording>()
    val microphone = Microphone(Levels(), onlyNear = false, onPiece = {}, onSaid = said::add, onLost = {})
    microphone.open()
    val lengths = List(2) { said.poll(10, TimeUnit.SECONDS)?.wav?.size.also(::assertNotNull)!! }
    assertTrue("$lengths", lengths[1] - lengths[0] in 1..(40 * size * 2))
    microphone.close()

    sound(List(60) { voice }, after = size)
    val muted = Microphone(Levels(), onlyNear = false, onPiece = {}, onSaid = said::add, onLost = {})
    muted.muted = true
    muted.open()
    assertNull(said.poll(500, TimeUnit.MILLISECONDS))
    assertFalse(muted.hearing)
    muted.close()
    muted.open() // too late: the conversation is over
    assertEquals(0, said.size)
  }

  @Test fun `says when Android takes the microphone away`() {
    sound(listOf(quiet), after = AudioRecord.ERROR_DEAD_OBJECT)
    val lost = CountDownLatch(1)
    val microphone = Microphone(Levels(), onlyNear = true, onPiece = {}, onSaid = {}, onLost = lost::countDown)
    microphone.open()
    assertTrue(lost.await(5, TimeUnit.SECONDS))
    microphone.close()
  }
}

package app.coco.core.voice

import app.coco.core.network.ApiException
import app.coco.core.ui.Hearing
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppMicrophoneTest {
  private class Server(var on: Boolean = true) : CloudVoice {
    var fails: Exception? = null
    var answer = CompletableDeferred("from the server")
    val got = mutableListOf<Int>()
    override suspend fun isOn() = on
    override suspend fun write(wav: ByteArray): String { got += wav.size; fails?.let { throw it }; return answer.await() }
  }

  private class Phone(var here: Boolean = true, var ready: Boolean = here) : PhoneVoice {
    var closed = 0
    var breaks = false
    override fun isHere() = here
    override suspend fun listen(): PhoneSpeech? = if (!ready) null else object : PhoneSpeech {
      var words = 0
      override suspend fun hear(samples: ShortArray): String { if (breaks) throw IOException("gone"); return List(++words) { "word" }.joinToString(" ") }
      override suspend fun finish() = "$words words."
      override fun close() { closed++ }
    }
  }

  private val sound = MutableSharedFlow<ShortArray>(extraBufferCapacity = 100)
  private val server = Server()
  private val phone = Phone()
  private var online = true
  private var signedIn = true
  private val said = mutableListOf<String>()
  private val field = Any()

  private fun TestScope.mic(record: () -> Flow<ShortArray> = { sound }) = AppMicrophone(this, { server.takeIf { signedIn } }, { online }, phone, record)
  private fun TestScope.speak(pieces: Int = 1) = repeat(pieces) { sound.tryEmit(ShortArray(1280) { 8000 }); runCurrent() }
  /** Ends the recording: the next piece is the last. */
  private fun TestScope.end(mic: AppMicrophone) { mic.done(); speak(); advanceUntilIdle() }

  @Test fun theServerWritesTheWholeRecording() = runTest {
    val mic = mic()
    server.answer = CompletableDeferred()
    mic.listen(field, said::add)
    runCurrent()
    assertEquals(Hearing.Recording, mic.hearing)
    speak(3)
    assertEquals(3, mic.levels.size)
    assertTrue(said.isEmpty())
    end(mic)
    assertEquals(Hearing.Writing, mic.hearing)
    assertEquals(listOf(44 + 3 * 2560), server.got)
    server.answer.complete("Hello.")
    advanceUntilIdle()
    assertEquals(listOf("Hello."), said)
    assertNull(mic.hearing)
  }

  @Test fun withoutAConnectionTheWordsAppearLive() = runTest {
    online = false
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    assertEquals(Hearing.Live, mic.hearing)
    speak(2)
    assertEquals(listOf("word", "word word"), said)
    end(mic)
    assertEquals("2 words.", said.last())
    assertTrue(phone.closed > 0)
  }

  @Test fun aServerThatDoesNotDoItLeavesItToThePhone() = runTest {
    server.on = false
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    assertEquals(Hearing.Live, mic.hearing)
    mic.cancel()
  }

  @Test fun whatTheServerFailedAtThePhoneWrites() = runTest {
    server.fails = IOException("offline")
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    speak(4)
    end(mic)
    assertEquals(listOf("4 words."), said)
    assertNull(mic.problem)
  }

  @Test fun aRecordingNobodyWroteCanBeTriedAgain() = runTest {
    phone.ready = false
    server.fails = ApiException(503, "ai_unavailable", "ChatGPT is busy")
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    speak()
    end(mic)
    val problem = mic.problem as VoiceProblem.NotWritten
    assertEquals("ChatGPT is busy", problem.reason)
    server.fails = null
    problem.again()
    advanceUntilIdle()
    assertEquals(listOf("from the server"), said)
    assertEquals(server.got[0], server.got[1])
    assertNull(mic.problem)
  }

  @Test fun saysWhatIsMissingWhenNobodyCan() = runTest {
    phone.ready = false
    online = false
    val mic = mic()
    mic.listen(field, said::add)
    advanceUntilIdle()
    assertEquals(VoiceProblem.Nobody(phone = true, offline = true), mic.problem)
    phone.here = false
    signedIn = false
    online = true
    mic.listen(field, said::add)
    advanceUntilIdle()
    assertEquals(VoiceProblem.Nobody(phone = false, offline = false), mic.problem)
    assertNull(mic.hearing)
  }

  @Test fun cancelledNothingIsWritten() = runTest {
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    speak(2)
    mic.cancel()
    advanceUntilIdle()
    assertTrue(said.isEmpty() && server.got.isEmpty())
    assertNull(mic.field)
    assertTrue(mic.levels.isEmpty())
  }

  @Test fun anotherFieldTakesTheMicrophoneOver() = runTest {
    online = false
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    val other = Any()
    val there = mutableListOf<String>()
    mic.listen(other, there::add)
    runCurrent()
    assertEquals(other, mic.field)
    speak()
    assertTrue(said.isEmpty())
    assertEquals(listOf("word"), there)
    mic.cancel()
  }

  @Test fun aBrokenMicrophoneIsSaid() = runTest {
    val mic = mic { flow { throw IOException("Another app uses the microphone") } }
    mic.listen(field, said::add)
    advanceUntilIdle()
    assertEquals(VoiceProblem.Broken("Another app uses the microphone"), mic.problem)
    assertTrue(server.got.isEmpty())
    online = false
    phone.breaks = true
    val live = mic()
    live.listen(field, said::add)
    runCurrent()
    speak()
    advanceUntilIdle()
    assertEquals(VoiceProblem.Broken("gone"), live.problem)
  }

  @Test fun silenceIsSaidToo() = runTest {
    server.answer = CompletableDeferred("")
    val mic = mic()
    mic.listen(field, said::add)
    runCurrent()
    speak()
    end(mic)
    assertEquals(VoiceProblem.Silence, mic.problem)
    assertFalse(said.any())
  }
}

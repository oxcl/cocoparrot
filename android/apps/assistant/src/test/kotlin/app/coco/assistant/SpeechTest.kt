package app.coco.assistant

import app.coco.assistant.call.Levels
import app.coco.assistant.call.Speech
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Role
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTest {
  private fun sentence(text: String) = CallEvent.Speaking(Role.Assistant, text, "en")

  @Test fun `says one sentence after the other, and nothing more once it is stopped`() = runBlocking {
    val said = mutableListOf<String>()
    val changes = mutableListOf<Boolean>()
    var end = CompletableDeferred<Unit>()
    var missing = 0
    val speech = Speech(
      say = { text, _ ->
        said += text
        end.await()
        text != "Three."
      },
      hush = { end.complete(Unit) },
      Levels(),
      onSpeaking = { changes += it },
      onNoVoice = { missing++ },
    )
    val running = launch { speech.run() }
    suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) delay(5) }
    speech.add(sentence("One."))
    speech.add(sentence("Two."))
    until { said.size == 1 }
    speech.stop()
    until { changes == listOf(true, false) }
    assertEquals(listOf("One."), said)
    end = CompletableDeferred(Unit)
    speech.add(sentence("Three."))
    speech.add(sentence("Four."))
    until { changes.size == 4 }
    assertEquals(listOf("One.", "Three.", "Four."), said)
    assertEquals(1, missing)
    running.cancel()
  }
}

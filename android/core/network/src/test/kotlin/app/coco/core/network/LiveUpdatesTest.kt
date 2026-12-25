package app.coco.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveUpdatesTest {
  private val frames = Channel<String>(Channel.UNLIMITED)
  private val live = LiveUpdates(frames.receiveAsFlow())
  private val updates = Channel<Set<String>?>(Channel.UNLIMITED)

  private fun running(update: suspend (Set<String>?) -> Unit = { updates.send(it) }, test: suspend () -> Unit) = runBlocking {
    val job = launch { live.run(update) }
    withTimeout(5_000) { test() }
    delay(200)
    job.cancel()
    assertEquals("nothing more than expected", true, updates.isEmpty)
  }

  @Test fun updatesEverythingAtFirst_thenWhatChanged() = running {
    frames.send("""{"rev":100}""")
    assertEquals(null, updates.receive())
    frames.send("""{"rev":110,"after":100,"topics":["a"]}""")
    frames.send("""{"rev":111,"after":110,"topics":["b"]}""")
    assertEquals(setOf("a", "b"), updates.receive())
    frames.send("pong:111")
    frames.send("something newer than this build")
  }

  @Test fun updatesEverything_whenSomethingWasMissed() = running {
    frames.send("""{"rev":100}""")
    updates.receive()
    frames.send("""{"rev":130,"after":120,"topics":["a"]}""")
    assertEquals(null, updates.receive())
    frames.send("pong:140")
    assertEquals(null, updates.receive())
    frames.send("""{"rev":150,"after":140,"topics":[]}""")
    assertEquals(null, updates.receive())
  }

  @Test fun asksAgainAtTheNextPong_afterAFailure() {
    var failures = 2
    running({ if (failures-- > 0) throw java.io.IOException("offline") else updates.send(it) }) {
      frames.send("""{"rev":100}""")
      delay(150)
      frames.send("pong:100")
      delay(150)
      frames.send("pong:100")
      assertEquals(null, updates.receive())
      frames.send("pong:100")
    }
  }

  @Test fun changesDuringAnUpdate_getOneMore() {
    val finish = CompletableDeferred<Unit>()
    running({ updates.send(it); if (it == null) finish.await() }) {
      frames.send("""{"rev":100}""")
      updates.receive()
      frames.send("""{"rev":110,"after":100,"topics":["a"]}""")
      delay(150)
      frames.send("""{"rev":111,"after":110,"topics":["b"]}""")
      finish.complete(Unit)
      assertEquals(setOf("a", "b"), updates.receive())
    }
  }

  @Test fun anUpdateCutOff_isDoneTheNextTime() {
    runBlocking {
      val job = launch { live.run { delay(60_000) } }
      frames.send("""{"rev":100}""")
      delay(200)
      job.cancel()
    }
    running {
      frames.send("""{"rev":100}""")
      assertEquals(null, updates.receive())
    }
  }
}

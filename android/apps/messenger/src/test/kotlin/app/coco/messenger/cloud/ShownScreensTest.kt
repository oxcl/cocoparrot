package app.coco.messenger.cloud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ShownScreensTest {
  private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  private val screens = ShownScreens(changed, retryMs = 60_000)
  private var loads = 0
  private var offline = false

  private fun CoroutineScope.show() = launch { screens.whileShown { loads++; if (offline) throw IOException("offline") } }
  private suspend fun settle() = repeat(20) { yield() }
  private fun check(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000, block) }

  @Test fun loadsOnOpening_andOnlyWhenSomethingChanged() = check {
    val screen = show()
    settle()
    assertEquals(1, loads)
    changed.tryEmit(Unit)
    settle()
    assertEquals(2, loads)
    screens.refreshAll()
    settle()
    assertEquals(3, loads)
    screen.cancelAndJoin()
    screens.refreshAll()
    changed.tryEmit(Unit)
    settle()
    assertEquals("closed", 3, loads)
  }

  @Test fun aFailedLoadIsTriedAgainOnceConnected() = check {
    offline = true
    val screen = show()
    settle()
    assertEquals(1, loads)
    offline = false
    screens.connected()
    settle()
    assertEquals(2, loads)
    screens.connected()
    settle()
    assertEquals("nothing to catch up on", 2, loads)
    screen.cancelAndJoin()
  }

  @Test fun theLiveUpdateHearsOfAFailure() = check {
    val screen = show()
    settle()
    offline = true
    assertTrue(runCatching { screens.refreshAll() }.exceptionOrNull() is IOException)
    screen.cancelAndJoin()
  }
}

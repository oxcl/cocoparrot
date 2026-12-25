package app.coco.core.push

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class PushFollowUpTest {
  private val context: Context = ContextWrapper(null)
  private var kept = 0
  private val original = PushFollowUp.keepAlive

  @Before fun fake() { PushFollowUp.keepAlive = { kept++ } }

  @After fun restore() { PushFollowUp.keepAlive = original }

  @Test fun slowWork_doesNotHoldUpTheNext_andTheProcessIsKeptUntilAllIsDone() = runBlocking {
    withTimeout(5_000) {
      val slow = CompletableDeferred<Unit>()
      val order = mutableListOf<String>()
      PushFollowUp.launch(context) { slow.await(); synchronized(order) { order += "slow" } }
      val quick = CompletableDeferred<Unit>()
      // Launching returned although the first is still waiting, and the second finishes before it.
      PushFollowUp.launch(context) { synchronized(order) { order += "quick" }; quick.complete(Unit) }
      quick.await()
      val idle = async { PushFollowUp.idle() }
      assertFalse(idle.isCompleted)
      slow.complete(Unit)
      idle.await()
      assertEquals(listOf("quick", "slow"), order)
      assertEquals(2, kept)
    }
  }

  @Test fun aFailureIsSwallowed() = runBlocking {
    withTimeout(5_000) {
      PushFollowUp.launch(context) { error("translation broke") }
      PushFollowUp.idle()
    }
  }
}

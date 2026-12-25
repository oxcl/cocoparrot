package app.coco.mail

import app.coco.core.common.MemoryKeyValueStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** "Check now and then": what arrived since the last check goes the way a push goes, once. */
class NewMailCheckTest {
  private val kv = MemoryKeyValueStore()
  private val asked = mutableListOf<Long?>()
  private val delivered = mutableListOf<String>()
  private var answer = NewMail(1_000)
  private var offline = false

  private fun check() = NewMailCheck(
    kv,
    fetch = {
      if (offline) throw java.io.IOException("offline")
      asked += it
      answer
    },
    deliver = { delivered += it.getValue("id") },
  )

  private fun item(id: String) = mapOf("kind" to "item", "app" to "mail", "id" to id, "thread" to id)

  @Test fun eachCheckAsksSinceTheServersTimeOfTheLast() = runTest {
    check().run()
    answer = NewMail(2_000, listOf(item("1:a")))
    check().run()
    answer = NewMail(3_000)
    check().run()
    assertEquals(listOf(null, 1_000L, 2_000L), asked)
    assertEquals(listOf("1:a"), delivered)
  }

  @Test fun nothingIsDeliveredTwice() = runTest {
    answer = NewMail(1_000, listOf(item("1:a")))
    check().run()
    answer = NewMail(2_000, listOf(item("1:a"), item("1:b")))
    check().run()
    assertEquals(listOf("1:a", "1:b"), delivered)
  }

  @Test fun aFailedCheckKeepsItsPlace() = runTest {
    check().run()
    offline = true
    try {
      check().run()
      fail("expected an IOException")
    } catch (_: java.io.IOException) {
    }
    offline = false
    check().run()
    assertEquals(listOf(null, 1_000L), asked)
    assertTrue(delivered.isEmpty())
  }

  @Test fun afterAReset_nothingOldIsAskedFor() = runTest {
    check().run()
    check().reset()
    check().run()
    assertEquals(listOf<Long?>(null, null), asked)
  }
}

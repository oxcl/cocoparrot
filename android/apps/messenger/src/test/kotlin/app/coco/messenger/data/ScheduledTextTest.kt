package app.coco.messenger.data

import app.coco.core.store.JdbcSqlDb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The texts that wait for their time, on a real SQLite. */
class ScheduledTextTest {
  private val db = JdbcSqlDb(PhoneState.SCHEMA)
  private val state = PhoneState(db)

  @After fun close() = db.close()

  private fun waiting() = state.scheduled.value.map { it.body }

  @Test fun theyWaitInTheOrderOfTheirTimes() {
    state.schedule(PHONE, 2, "+1 555", "later", listOf("a", "b"), 50)
    state.schedule(7, -1, "+1 556", "sooner", emptyList(), 40)
    assertEquals(listOf("sooner", "later"), waiting())
    val later = state.scheduled.value.last()
    assertEquals(listOf("a", "b"), later.pictures)
    assertEquals(PHONE to 2, later.line to later.subId)
    assertEquals(emptyList<String>(), state.scheduled.value.first().pictures)
    assertEquals(state.scheduled.value, PhoneState(db).scheduled.value) // after a restart too
    assertFalse(state.isEmpty())
  }

  @Test fun eachIsTakenOnce_andOneThatWasNotSentStaysToBeSentAgain() {
    state.schedule(PHONE, 1, "1", "due", emptyList(), 40)
    state.schedule(PHONE, 1, "1", "not yet", emptyList(), 60)
    assertEquals(listOf("due"), state.takeDue(40).map { it.body })
    assertEquals(emptyList<ScheduledText>(), state.takeDue(45))
    val failed = state.scheduled.value.first()
    assertTrue(failed.failed)
    state.reschedule(failed.id, "changed", 70)
    assertEquals(listOf("not yet", "changed"), waiting())
    assertEquals(listOf("not yet", "changed"), state.takeDue(70).map { it.body })
    state.scheduled.value.forEach { state.unschedule(it.id) }
    assertTrue(state.isEmpty())
  }

  @Test fun oneCanBeTakenBackUntilItIsOnItsWay() {
    state.schedule(PHONE, 1, "1", "a", emptyList(), 40)
    state.schedule(PHONE, 1, "1", "b", emptyList(), 50)
    val (a, b) = state.scheduled.value
    assertTrue(state.takeBack(b.id))
    assertFalse(state.takeBack(b.id))
    state.takeDue(40)
    assertFalse(state.takeBack(a.id))
    assertEquals(listOf("a"), waiting())
  }

  @Test fun thoseForAnotherPhoneGoWithTheAccount() {
    state.schedule(PHONE, 1, "1", "mine", emptyList(), 40)
    state.schedule(7, -1, "1", "through the other phone", emptyList(), 40)
    state.release()
    assertEquals(listOf("mine"), waiting())
    state.clear()
    assertEquals(emptyList<String>(), waiting())
  }
}

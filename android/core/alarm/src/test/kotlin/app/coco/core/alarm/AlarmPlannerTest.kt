package app.coco.core.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmPlannerTest {
  private val min = 60_000L
  private val due = 1_000_000_000L
  private val until = due + 120 * min

  private fun thing(style: AlarmStyle = AlarmStyle.ALARM, key: String = "a", nagMax: Int = 6) = DueAlarm(key, due, until, AlarmRule(style, nagMax = nagMax))

  private fun plan(d: DueAlarm, state: AlarmState?, now: Long, next: Long? = null) = AlarmPlanner.plan(listOf(d), next, listOfNotNull(state), now)

  private fun AlarmPlan.rings() = steps.filterIsInstance<AlarmStep.Ring>().map { it.rings }

  @Test fun wakesAtTheNextThingWhenNothingIsDue() {
    assertEquals(AlarmPlan(emptyList(), due), AlarmPlanner.plan(emptyList(), due, emptyList(), due - 5))
    assertNull(AlarmPlanner.plan(emptyList(), null, emptyList(), due).wakeAt)
    // Listed too early: it waits.
    assertEquals(AlarmPlan(emptyList(), due), plan(thing(), null, due - 5))
  }

  @Test fun ringsWhenAThingComesDue() {
    val plan = plan(thing(), null, due + 1000)
    assertEquals(listOf(AlarmStep.Ring(thing(), 1)), plan.steps)
    assertEquals(due + 1000 + 10 * min, plan.wakeAt)
  }

  @Test fun ringsAgainAfterTheNagIntervalAndStopsAfterTheLimit() {
    for (style in listOf(AlarmStyle.ALARM, AlarmStyle.NAG)) {
      val early = plan(thing(style), AlarmState("a", 1, due), due + 9 * min)
      assertTrue(early.steps.isEmpty())
      assertEquals(due + 10 * min, early.wakeAt)
      assertEquals(listOf(2), plan(thing(style), AlarmState("a", 1, due), due + 10 * min).rings())
      // The sixth repeat is the last: after it only the end is waited for.
      val last = plan(thing(style), AlarmState("a", 6, due), due + 60 * min)
      assertEquals(listOf(7), last.rings())
      assertEquals(until, last.wakeAt)
      val spent = plan(thing(style), AlarmState("a", 7, due), due + 90 * min)
      assertTrue(spent.steps.isEmpty())
      assertEquals(until, spent.wakeAt)
    }
  }

  @Test fun withoutRepeatsItRingsOnce() {
    val first = plan(thing(nagMax = 0), null, due)
    assertEquals(listOf(1), first.rings())
    assertEquals(until, first.wakeAt)
    assertTrue(plan(thing(nagMax = 0), AlarmState("a", 1, due), due + 60 * min).steps.isEmpty())
  }

  @Test fun aSingleNotificationNeverRepeats() {
    val first = plan(thing(AlarmStyle.NOTIFICATION), null, due)
    assertEquals(listOf(1), first.rings())
    assertEquals(until, first.wakeAt)
    assertTrue(plan(thing(AlarmStyle.NOTIFICATION), AlarmState("a", 1, due), due + 30 * min).steps.isEmpty())
  }

  @Test fun snoozeIsSilentUntilItEndsAndThenStartsOver() {
    for (style in AlarmStyle.entries) {
      val state = AlarmState("a", 5, due, snoozedUntil = due + 10 * min)
      val quiet = plan(thing(style), state, due + 5 * min)
      assertTrue(quiet.steps.isEmpty())
      assertEquals(due + 10 * min, quiet.wakeAt)
      assertEquals(listOf(1), plan(thing(style), state, due + 10 * min).rings())
    }
  }

  @Test fun aDismissedThingNeverRingsAgainWhileItIsDue() {
    for (style in AlarmStyle.entries) {
      val state = AlarmState("a", 1, due, dismissed = true)
      val plan = plan(thing(style), state, due + 60 * min)
      assertTrue(plan.steps.isEmpty())
      assertEquals(until, plan.wakeAt)
      // Once it is no longer due nothing about it is kept.
      assertEquals(listOf(AlarmStep.Clear("a")), AlarmPlanner.plan(emptyList(), null, listOf(state), until).steps)
    }
  }

  @Test fun theEndClearsEvenWhenTheAppStillListsIt() {
    val plan = plan(thing(), AlarmState("a", 2, due), until, next = until + 5)
    assertEquals(listOf(AlarmStep.Clear("a")), plan.steps)
    assertEquals(until + 5, plan.wakeAt)
    assertTrue(plan(thing(), null, until).steps.isEmpty())
  }

  @Test fun manyThingsEachFollowTheirOwnState() {
    val now = due + 20 * min
    val all = listOf(thing(key = "new"), thing(key = "nagging"), thing(key = "snoozed"), thing(key = "dismissed"), thing(AlarmStyle.NOTIFICATION, "shown"), thing(key = "new"))
    val states = listOf(
      AlarmState("nagging", 2, due + 10 * min), AlarmState("snoozed", 1, due, snoozedUntil = now + 3 * min), AlarmState("dismissed", 1, due, dismissed = true),
      AlarmState("shown", 1, due), AlarmState("gone", 3, due),
    )
    val plan = AlarmPlanner.plan(all, due + 500 * min, states, now)
    assertEquals(listOf(AlarmStep.Ring(all[0], 1), AlarmStep.Ring(all[1], 3), AlarmStep.Clear("gone")), plan.steps)
    assertEquals(now + 3 * min, plan.wakeAt)
  }
}

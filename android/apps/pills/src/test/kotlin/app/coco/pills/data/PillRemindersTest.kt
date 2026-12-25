package app.coco.pills.data

import app.coco.core.alarm.AlarmStyle
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppReminder
import app.coco.core.handover.Restart
import app.coco.core.store.JdbcSqlDb
import app.coco.pills.core.MISSED
import app.coco.pills.core.Pill
import app.coco.pills.core.REMINDER_NAG
import app.coco.pills.core.SKIPPED
import app.coco.pills.core.STOCK_REFILL
import app.coco.pills.core.Schedule
import app.coco.pills.core.TAKEN
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PillRemindersTest {
  private val hour = 3_600_000L
  private val day = 24 * hour
  private val start = 1_798_000_000_000L
  private var now = start
  private var synced = 0
  private val repo = PillsRepository(JdbcSqlDb(LocalDb.SCHEMA)) { now }
  private val source = PillReminders({ repo }, onAnswered = { synced++ })

  private fun pill(from: String) = Pill(
    "p", "Ibuprofen", "400 mg", schedule = Schedule.Interval(360, from, start), startAt = 0, notes = "with food",
    reminder = REMINDER_NAG, nightAlarm = true, missedAfterMin = 60, updatedAt = 0,
  )

  private fun list(): List<AppReminder> = runBlocking { source.reminders(now) }
  private fun hours(r: AppReminder) = r.times.map { (it.dueAt - start) / hour }
  private fun answer(dueAt: Long, button: String) = runBlocking { source.onAnswers(listOf(AppAnswer("p", dueAt, button, now))) }
  private fun record(dueAt: Long) = repo.state.value.records("p")[dueAt]

  @Test fun aPillWithItsTimesForAMonth() {
    repo.createPill(pill("clock"), 200.0)
    val r = list().single()
    assertEquals("Ibuprofen 400 mg", r.title)
    assertEquals("Take 1 tablet · with food", r.text)
    assertEquals(listOf("take", "skip"), r.buttons.map { it.id })
    assertEquals(AlarmStyle.NAG, r.rule.style)
    assertTrue(r.nightAlarm)
    assertNull(r.restart)
    assertEquals((0..120).map { it * 6L }, hours(r))
    assertEquals(r.times[0].dueAt + hour, r.times[0].until)
  }

  @Test fun countedFromTheLastDose_itGoesOnAsIfNobodyAnswered() {
    repo.createPill(pill("taken"), 200.0)
    val r = list().single()
    assertEquals(Restart("take", 6 * hour), r.restart)
    assertEquals(listOf(0L, 6L, 12L, 18L), hours(r).take(4))
    now += hour / 2
    answer(start, "take")
    assertEquals(TAKEN, record(start)!!.status)
    assertEquals(start + 6 * hour + hour / 2, list().single().times[0].dueAt)
    assertEquals(1, synced)
  }

  @Test fun aMissedOneStaysForAWhile_soThatASnoozeOfItStillRings() {
    repo.createPill(pill("clock"), 200.0)
    now += 2 * hour
    assertEquals(0L, hours(list().single())[0])
    assertEquals(MISSED, record(start)!!.status)
    answer(start, "take")
    assertEquals(TAKEN, record(start)!!.status)
    assertEquals(6L, hours(list().single())[0])
    now += 40 * hour
    // Those missed in the last half day, and what comes.
    assertEquals(30L, hours(list().single())[0])
  }

  @Test fun theSameAnswerTwice_orOneFromBeforeAChange_doesNothing() {
    repo.createPill(pill("clock"), 200.0)
    val early = AppAnswer("p", start, "skip", now)
    now += 60_000
    repo.answer("p", start, TAKEN, java.time.ZoneId.systemDefault())
    runBlocking { source.onAnswers(listOf(early)) }
    assertEquals(TAKEN, record(start)!!.status)
    answer(start + 6 * hour, "skip")
    assertEquals(SKIPPED, record(start + 6 * hour)!!.status)
  }

  @Test fun lowStock_onceADayUntilThereIsMore() {
    repo.createPill(pill("clock").copy(restockThreshold = 10.0), 3.0)
    val low = list().last()
    assertEquals("low:p", low.id)
    assertEquals("Only 3 tablets left. Time to buy more.", low.text)
    assertTrue(low.buttons.isEmpty())
    assertEquals(listOf(now, now + day), low.times.take(2).map { it.dueAt })
    now += day + hour
    assertEquals(start + day, list().last().times[0].dueAt)
    repo.addStock("p", STOCK_REFILL, 100.0)
    assertEquals(listOf("p"), list().map { it.id })
  }

  @Test fun nothingForAnArchivedPill() {
    repo.createPill(pill("clock"), 200.0)
    repo.setArchived("p", true)
    assertTrue(list().isEmpty())
  }
}

package app.coco.pills.data

import app.coco.core.store.JdbcSqlDb
import app.coco.pills.core.Dose
import app.coco.pills.core.MISSED
import app.coco.pills.core.Pill
import app.coco.pills.core.STOCK_ADJUST
import app.coco.pills.core.STOCK_REFILL
import app.coco.pills.core.Schedule
import app.coco.pills.core.SKIPPED
import app.coco.pills.core.StockEntry
import app.coco.pills.core.TAKEN
import app.coco.pills.core.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class PillsRepositoryTest {
  private val zone = ZoneId.of("Europe/Berlin")
  private fun at(iso: String) = ZonedDateTime.parse("$iso[Europe/Berlin]").toInstant().toEpochMilli()
  private var now = at("2026-12-20T07:00:00+01:00")
  private val repo = PillsRepository(JdbcSqlDb(LocalDb.SCHEMA)) { now }

  private fun pill(id: String = "pill-0001", threshold: Double? = 5.0) = Pill(
    id = id, name = "Vitamin D", schedule = Schedule.Calendar(1, "day", listOf("08:00"), "2026-12-20"),
    startAt = 0, restockThreshold = threshold, updatedAt = 0,
  )

  @Test fun createsAPillWithItsStock() {
    repo.createPill(pill(), 30.0)
    val snap = repo.state.value
    assertEquals(1, snap.pills.size)
    assertEquals(30.0, snap.stock("pill-0001"), 0.0)
    assertEquals(now, snap.pills.single().startAt)
  }

  @Test fun takingTheFirstDoseNowRecordsItAndSchedulesTheNextOneAnIntervalLater() {
    val cold = pill(threshold = null).copy(schedule = Schedule.Interval(360, "taken", now))
    repo.createPill(cold, 12.0, takeFirstNow = true)
    val snap = repo.state.value
    val dose = snap.records("pill-0001").values.single()
    assertEquals(TAKEN, dose.status)
    assertEquals(now, dose.dueAt)
    assertEquals(11.0, snap.stock("pill-0001"), 0.0)
    val next = Timetable.nextDose(snap.pills.single(), snap.records("pill-0001"), zone, now + 60_000)!!
    assertEquals(now + 6 * 3_600_000L, next.dueAt)
  }

  @Test fun aCoursePillTakenFirstNowIsArchivedWhenThatWasTheLastOne() {
    val course = pill(threshold = null).copy(schedule = Schedule.Interval(360, "taken", now))
    repo.createPill(course, 1.0, takeFirstNow = true)
    assertNotNull(repo.state.value.pills.single().archivedAt)
  }

  @Test fun takenTakesFromTheStockAndSkippedDoesNot() {
    repo.createPill(pill(), 30.0)
    now = at("2026-12-20T08:05:00+01:00")
    assertEquals(AnswerResult.OK, repo.answer("pill-0001", at("2026-12-20T08:00:00+01:00"), TAKEN, zone))
    assertEquals(29.0, repo.state.value.stock("pill-0001"), 0.0)
    now = at("2026-12-21T08:05:00+01:00")
    repo.answer("pill-0001", at("2026-12-21T08:00:00+01:00"), SKIPPED, zone)
    assertEquals(29.0, repo.state.value.stock("pill-0001"), 0.0)
  }

  @Test fun refusesADoseThatIsNotOnTheSchedule() {
    repo.createPill(pill(), 30.0)
    assertEquals(AnswerResult.NOT_ON_SCHEDULE, repo.answer("pill-0001", at("2026-12-20T09:00:00+01:00"), TAKEN, zone))
    assertEquals(AnswerResult.NO_SUCH_PILL, repo.answer("nope", 1, TAKEN, zone))
  }

  @Test fun aTemporaryPillIsArchivedWhenItsStockRunsOut() {
    repo.createPill(pill(threshold = null), 1.0)
    now = at("2026-12-20T08:01:00+01:00")
    repo.answer("pill-0001", at("2026-12-20T08:00:00+01:00"), TAKEN, zone)
    assertNotNull(repo.state.value.pill("pill-0001")!!.archivedAt)
  }

  @Test fun anOngoingPillIsNeverArchivedByItsStock() {
    repo.createPill(pill(), 1.0)
    now = at("2026-12-20T08:01:00+01:00")
    repo.answer("pill-0001", at("2026-12-20T08:00:00+01:00"), TAKEN, zone)
    assertNull(repo.state.value.pill("pill-0001")!!.archivedAt)
  }

  @Test fun countingSetsTheStockAndRefillingAddsToIt() {
    repo.createPill(pill(), 30.0)
    repo.addStock("pill-0001", STOCK_ADJUST, 12.0)
    assertEquals(12.0, repo.state.value.stock("pill-0001"), 0.0)
    repo.addStock("pill-0001", STOCK_REFILL, 20.0)
    assertEquals(32.0, repo.state.value.stock("pill-0001"), 0.0)
    val refill = repo.state.value.stock["pill-0001"]!!.single { it.kind == STOCK_REFILL }
    repo.removeStock(refill.id)
    assertEquals(12.0, repo.state.value.stock("pill-0001"), 0.0)
  }

  @Test fun writesMissedDosesAfterTheirWindow() {
    repo.createPill(pill(), 30.0)
    now = at("2026-12-21T12:00:00+01:00")
    // Both days' doses (08:00, window to 10:00) are past.
    assertEquals(2, repo.reconcileMissed(zone))
    assertTrue(repo.state.value.records("pill-0001").values.all { it.status == MISSED })
    assertEquals(0, repo.reconcileMissed(zone))
  }

  @Test fun changingTheScheduleStartsItAfreshAndKeepsTheMissed() {
    repo.createPill(pill(), 30.0)
    now = at("2026-12-21T12:00:00+01:00")
    repo.updatePill(pill().copy(schedule = Schedule.Calendar(1, "day", listOf("09:00"), "2026-12-21")), zone)
    val snap = repo.state.value
    assertEquals(now, snap.pills.single().startAt)
    assertEquals(2, snap.records("pill-0001").size)
  }

  @Test fun deletingLeavesATombstoneToSyncAndNothingElse() {
    repo.createPill(pill(), 30.0)
    repo.deletePill("pill-0001")
    assertTrue(repo.state.value.pills.isEmpty())
    assertTrue(repo.state.value.stock.isEmpty())
    val dirty = repo.dirty(100)
    assertTrue(dirty.pills.single() is PillChange.Delete)
    repo.applySync(dirty, PillsRepository.Remote(emptyList(), emptyList(), emptyList()), 7)
    assertTrue(repo.dirty(100).isEmpty)
    assertEquals(7, repo.cursor)
  }

  @Test fun syncSendsWhatChangedAndMergesWhatCameBack() {
    repo.createPill(pill(), 30.0)
    val dirty = repo.dirty(100)
    assertEquals(1, dirty.pills.size)
    assertEquals(1, dirty.stock.size)
    val remoteDose = Dose("pill-0001", at("2026-12-20T08:00:00+01:00"), TAKEN, now, 1.0, now + 5)
    val remoteStock = StockEntry("remote-1", "pill-0001", STOCK_REFILL, 10.0, now, "", now, false)
    repo.applySync(dirty, PillsRepository.Remote(emptyList(), listOf(remoteDose), listOf(remoteStock)), 3)
    assertTrue(repo.dirty(100).isEmpty)
    assertEquals(39.0, repo.state.value.stock("pill-0001"), 0.0)
  }

  @Test fun aRemoteTakenBeatsALocalMissed() {
    repo.createPill(pill(), 30.0)
    now = at("2026-12-21T12:00:00+01:00")
    repo.reconcileMissed(zone)
    val due = repo.state.value.records("pill-0001").keys.min()
    val taken = Dose("pill-0001", due, TAKEN, due, 1.0, now - 1000)
    repo.applySync(repo.dirty(100), PillsRepository.Remote(emptyList(), listOf(taken), emptyList()), 4)
    assertEquals(TAKEN, repo.state.value.records("pill-0001")[due]!!.status)
  }

  @Test fun signingOutEmptiesThePhone() {
    repo.createPill(pill(), 30.0)
    repo.clear()
    assertTrue(repo.state.value.pills.isEmpty())
    assertEquals(0, repo.cursor)
  }
}

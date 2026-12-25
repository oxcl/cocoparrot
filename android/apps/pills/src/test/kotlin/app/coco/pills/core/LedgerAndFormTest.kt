package app.coco.pills.core

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class LedgerAndFormTest {
  private val zone = ZoneId.of("Europe/Berlin")
  private fun dose(due: Long, status: String, amount: Double = 1.0, updatedAt: Long = 0) = Dose("p", due, status, due, amount, updatedAt)
  private fun entry(delta: Double, deleted: Boolean = false) = StockEntry("e$delta", "p", STOCK_REFILL, delta, 0, "", 0, deleted)

  @Test fun saysHowLongASupplyLasts() {
    val twice = PillForm(times = listOf("08:00", "20:00"))
    assertEquals("about 5 days", twice.daysOf(11.0))
    assertEquals("about 1 day", twice.daysOf(2.0))
    assertEquals("less than a day", twice.daysOf(1.0))
    assertEquals(null, twice.daysOf(0.0))
  }

  @Test fun theIconFollowsTheKindUntilItIsChosen() {
    assertEquals("💉", PillForm().withForm("injection").icon)
    assertEquals("💊", PillForm().withForm("injection").withForm("capsule").icon)
    val chosen = PillForm(icon = "🌿").withForm("drops")
    assertEquals("🌿", chosen.icon)
    assertEquals("🌿", (chosen.toPill(null, zone, 0, ) as? PillForm.Result.Ok)?.pill?.icon ?: "🌿")
  }

  @Test fun theNightTickOnlyCountsForNotifications() {
    fun saved(f: PillForm) = (f.toPill(null, zone, 0) as PillForm.Result.Ok).pill
    assertTrue(saved(ready { copy(rule = AlarmRule(AlarmStyle.NAG), nightAlarm = true) }).nightAlarm)
    assertFalse(saved(ready { copy(rule = AlarmRule(AlarmStyle.ALARM), nightAlarm = true) }).nightAlarm)
    assertTrue(PillForm.of(saved(ready { copy(rule = AlarmRule(AlarmStyle.NOTIFICATION), nightAlarm = true) })).nightAlarm)
  }

  @Test fun stockIsTheEntriesMinusWhatWasTaken() {
    val s = Ledger.stock(listOf(entry(30.0), entry(5.0, deleted = true)), listOf(dose(1, TAKEN, 2.0), dose(2, SKIPPED, 0.0), dose(3, MISSED, 0.0)))
    assertEquals(28.0, s, 0.0)
    assertEquals(0.0, Ledger.shown(-1.5), 0.0)
  }

  @Test fun lowMeansAtOrBelowTheLevelOfAnOngoingActivePill() {
    val p = Pill("p", "p", schedule = Schedule.Interval(480, "taken", 0), startAt = 0, restockThreshold = 5.0, updatedAt = 0)
    assertTrue(Ledger.isLow(p, 5.0))
    assertFalse(Ledger.isLow(p, 6.0))
    assertFalse(Ledger.isLow(p.copy(restockThreshold = null), 0.0))
    assertFalse(Ledger.isLow(p.copy(archivedAt = 1), 0.0))
  }

  @Test fun mergeFollowsTheServersRules() {
    val taken = dose(1, TAKEN, updatedAt = 5)
    val missed = dose(1, MISSED, 0.0, updatedAt = 9)
    assertEquals(taken, Merge.dose(missed, taken))
    assertEquals(taken, Merge.dose(taken, missed))
    assertEquals(missed, Merge.dose(null, missed))
    val skipped = dose(1, SKIPPED, 0.0, updatedAt = 8)
    assertEquals(skipped, Merge.dose(taken, skipped))
  }

  @Test fun formatsAmountsWithoutTrailingZeros() {
    assertEquals("2", formatAmount(2.0))
    assertEquals("0.5", formatAmount(0.5))
    assertEquals("2.25", formatAmount(2.25))
    assertEquals(listOf("0 capsules", "0.5 tablet", "1 capsule", "2 capsules", "5 ml", "2 puff"), listOf(amountText(0.0, "capsule"), amountText(0.5, "tablet"), amountText(1.0, "capsule"), amountText(2.0, "capsule"), amountText(5.0, "ml"), amountText(2.0, "puff")))
  }

  private fun ready(extra: PillForm.() -> PillForm = { this }) = PillForm(name = "Vitamin D", stock = "30", threshold = "10").extra()

  @Test fun formChecksWhatTheServerChecks() {
    assertTrue(ready().toPill(null, zone, 0) is PillForm.Result.Ok)
    assertTrue(ready { copy(name = " ") }.toPill(null, zone, 0) is PillForm.Result.Error)
    assertTrue(ready { copy(doseAmount = "0") }.toPill(null, zone, 0) is PillForm.Result.Error)
    assertTrue(ready { copy(times = emptyList()) }.toPill(null, zone, 0) is PillForm.Result.Error)
    // A pill for a while needs stock: it ends when the stock does.
    assertTrue(ready { copy(ongoing = false, stock = "0") }.toPill(null, zone, 0) is PillForm.Result.Error)
    assertTrue(ready { copy(ongoing = false, stock = "12", threshold = "") }.toPill(null, zone, 0) is PillForm.Result.Ok)
    assertTrue(ready { copy(frequency = Frequency.HOURS, intervalEvery = "0") }.toPill(null, zone, 0) is PillForm.Result.Error)
  }

  @Test fun eachStepSaysWhatIsWrongWithItself() {
    val f = PillForm()
    assertEquals("Give the pill a name", f.problem(Step.WHAT, null))
    assertNull(f.copy(name = "a").problem(Step.WHAT, null))
    assertNull(f.problem(Step.DOSE, null))
    assertNotNull(f.copy(doseAmount = "x").problem(Step.DOSE, null))
    assertNotNull(f.copy(frequency = Frequency.REPEAT, every = "0").problem(Step.FREQUENCY, null))
    assertNull(f.copy(frequency = Frequency.DAILY, every = "0").problem(Step.FREQUENCY, null))
    assertNotNull(f.copy(frequency = Frequency.HOURS, intervalEvery = "1", intervalUnit = "minutes").problem(Step.WHEN, null))
    assertNotNull(f.problem(Step.SUPPLY, null))
    assertNull(f.copy(stock = "10", threshold = "3").problem(Step.SUPPLY, null))
    // Changing a pill doesn't ask for stock again.
    val existing = Pill("p", "a", schedule = Schedule.Interval(480, "taken", 0), startAt = 0, restockThreshold = 3.0, updatedAt = 0)
    assertNull(PillForm.of(existing).problem(Step.SUPPLY, existing))
    assertEquals(Step.SUPPLY, f.copy(name = "a").firstProblem(null)?.first)
  }

  @Test fun theFormFollowsTheKindOfPillUnlessChangedByHand() {
    val liquid = PillForm().withForm("liquid")
    assertEquals("ml", liquid.doseUnit)
    assertEquals("5", liquid.doseAmount)
    assertEquals("drops", liquid.withForm("drops").doseUnit)
    assertEquals("sachet", liquid.withForm("sachet").doseUnit)
    assertTrue("sachet" in FORMS)
    // "Other" is the one kind whose unit the person names; it is kept while the kind stays "other" and dropped otherwise.
    val other = PillForm().withForm("other").copy(doseUnit = "scoop", doseAmount = "2")
    assertEquals("scoop", other.withForm("other").doseUnit)
    assertEquals("2", other.doseAmount)
    assertEquals("capsule", other.withForm("capsule").doseUnit)
    assertEquals("2", other.withForm("capsule").doseAmount)
    assertEquals("Say what one dose is (scoop, patch, puff…)", PillForm(name = "a").withForm("other").copy(doseUnit = " ").problem(Step.WHAT, null))
  }

  @Test fun suggestsRestockAtAboutAWeekOfDoses() {
    assertEquals(14.0, PillForm(times = listOf("08:00", "20:00")).suggestedThreshold(), 0.0)
    assertEquals(21.0, PillForm(frequency = Frequency.HOURS, intervalEvery = "8").suggestedThreshold(), 0.0)
    assertEquals(1.0, PillForm(frequency = Frequency.REPEAT, every = "1", unit = "month").suggestedThreshold(), 0.0)
    assertEquals(2.0, PillForm(times = listOf("08:00"), doseAmount = "0.5").copy(frequency = Frequency.REPEAT, every = "1", unit = "day", doseAmount = "2").perDay()!!, 0.0)
  }

  @Test fun showsTheNextDosesOfAScheduleBeingBuilt() {
    val now = ZonedDateTimeAt("2026-12-20T09:00:00+01:00")
    val daily = PillForm(times = listOf("08:00", "20:00")).upcoming(null, zone, now)
    assertEquals(listOf("2026-12-20T20:00", "2026-12-21T08:00", "2026-12-21T20:00"), daily.map { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().toString() })
    val monthly = PillForm(frequency = Frequency.REPEAT, every = "1", unit = "month", times = listOf("10:00")).upcoming(null, zone, now, 2)
    assertEquals(listOf("2026-12-20T10:00", "2027-01-20T10:00"), monthly.map { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().toString() })
    val tomorrow = PillForm(frequency = Frequency.REPEAT, every = "1", unit = "month", times = listOf("10:00"), startTomorrow = true).upcoming(null, zone, now, 1)
    assertEquals("2026-12-21T10:00", java.time.Instant.ofEpochMilli(tomorrow.single()).atZone(zone).toLocalDateTime().toString())
    // While the schedule has a problem there is nothing to show.
    assertTrue(PillForm(times = emptyList()).upcoming(null, zone, now).isEmpty())
    assertEquals("Every 2 days at 08:00", PillForm(frequency = Frequency.REPEAT, every = "2").describeSchedule(null, zone, now))
  }

  @Test fun takingTheFirstOneNowMovesTheNextDoseAnIntervalAway() {
    val now = ZonedDateTimeAt("2026-12-20T07:13:00+01:00")
    val cold = PillForm(name = "Cold", frequency = Frequency.HOURS, intervalEvery = "6", stock = "12", threshold = "")
    assertTrue(cold.takesFirstNow(null))
    assertEquals(listOf(now + 6 * 3_600_000L), cold.upcoming(null, zone, now))
    assertEquals(listOf(1, 2, 3).map { now + it * 6 * 3_600_000L }, cold.copy(intervalFrom = "clock").upcoming(null, zone, now))
    assertTrue((cold.copy(ongoing = false).toPill(null, zone, now) as PillForm.Result.Ok).takeFirstNow)
    // A set start time is a reminder at that time, and changing a pill never records a dose.
    assertFalse(cold.copy(firstAt = "09:00").takesFirstNow(null))
    assertEquals(1, cold.copy(firstAt = "09:00").upcoming(null, zone, now, 1).size)
    val existing = Pill("p", "Cold", schedule = Schedule.Interval(360, "taken", now), startAt = 0, updatedAt = 0)
    assertFalse(PillForm.of(existing).takesFirstNow(existing))
  }

  private fun ZonedDateTimeAt(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()

  @Test fun formKeepsTheIntervalStartWhenNothingChanged() {
    val first = 1_000_000L
    val existing = Pill("p", "Cold", schedule = Schedule.Interval(480, "taken", first), startAt = 0, restockThreshold = 3.0, updatedAt = 0)
    val r = PillForm.of(existing).toPill(existing, zone, 5_000_000L) as PillForm.Result.Ok
    assertEquals(Schedule.Interval(480, "taken", first), r.pill.schedule)
  }
}

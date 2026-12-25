package app.coco.pills.core

import kotlin.math.round

/** The stock of a pill: starts, refills and counts, minus what was taken (docs/pills/API.md "Stock"). */
object Ledger {
  /** Can dip below 0 when more was taken than counted; show [shown]. */
  fun stock(entries: Collection<StockEntry>, doses: Collection<Dose>): Double =
    round((entries.filter { !it.deleted }.sumOf { it.delta } - doses.filter { it.status == TAKEN }.sumOf { it.amount }) * 1e6) / 1e6

  fun shown(stock: Double) = maxOf(0.0, stock)

  /** At or below the restock level (ongoing pills only). */
  fun isLow(p: Pill, stock: Double) = p.isActive && p.restockThreshold != null && shown(stock) <= p.restockThreshold
}

/**
 * Entered twice, on two phones that didn't know of each other: the same medicine, dose and times. One counted from the last
 * dose is never taken for another: what was taken of it on one phone has no place among the times of the other.
 */
fun Pill.isSameAs(other: Pill): Boolean {
  fun same(a: String, b: String) = a.filterNot(Char::isWhitespace).equals(b.filterNot(Char::isWhitespace), ignoreCase = true)
  val times = schedule
  val others = other.schedule
  return same(name, other.name) && same(strength, other.strength) && doseAmount == other.doseAmount && doseUnit == other.doseUnit && when {
    times is Schedule.Calendar && others is Schedule.Calendar ->
      times.every == others.every && times.unit == others.unit && times.times.toSet() == others.times.toSet() &&
        // Every day is every day, whenever it began.
        (times.start == others.start || (times.every == 1 && times.unit == "day"))
    times is Schedule.Interval && others is Schedule.Interval ->
      times.from == "clock" && others.from == "clock" && times.everyMinutes == others.everyMinutes &&
        (times.first - others.first) % (times.everyMinutes * 60_000L) == 0L
    else -> false
  }
}

/** The rules that settle two versions of the same thing (the same on the server: workers/pills/src/store.ts). */
object Merge {
  fun pill(local: Pill?, remote: Pill): Pill = if (local == null || remote.updatedAt >= local.updatedAt) remote else local

  /** Taken and skipped beat missed; between two answers the newest wins. */
  fun dose(local: Dose?, remote: Dose): Dose = when {
    local == null || local.status == MISSED -> remote
    remote.status != MISSED && remote.updatedAt >= local.updatedAt -> remote
    else -> local
  }

  fun stock(local: StockEntry?, remote: StockEntry): StockEntry = if (local == null || remote.updatedAt >= local.updatedAt) remote else local
}

/** Formats a number of pills or millilitres without trailing zeros: 2, 0.5, 2.25. */
fun formatAmount(n: Double): String {
  val r = round(n * 100) / 100
  return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
}

private val COUNTED = setOf("tablet", "capsule", "sachet", "injection", "dose")

/** An amount in words: "1 capsule", "2 capsules", "0.5 tablet", "5 ml". A unit the person named stays as it is. */
fun amountText(n: Double, unit: String): String = "${formatAmount(n)} ${unitText(n, unit)}"

/** The [unit] as it is said after the number [n]: "capsule" or "capsules". */
fun unitText(n: Double, unit: String): String = if (unit in COUNTED && (n > 1 || n == 0.0)) "${unit}s" else unit

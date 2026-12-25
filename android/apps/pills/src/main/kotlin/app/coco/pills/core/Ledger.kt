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

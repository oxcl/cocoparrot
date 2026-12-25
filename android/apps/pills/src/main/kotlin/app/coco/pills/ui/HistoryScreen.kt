package app.coco.pills.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.coco.core.ui.EmptyState
import app.coco.core.ui.rowBlocks
import app.coco.pills.core.Dose
import app.coco.pills.core.MISSED
import app.coco.pills.core.TAKEN
import app.coco.pills.core.amountText
import java.time.ZoneId

/** What was taken, skipped and missed, newest first, a block per day. */
@Composable
fun HistoryScreen(onOpenPill: (String) -> Unit) {
  val repo = rememberRepo()
  val snap = rememberSnapshot()
  val doses = remember(snap) { snap.doses.values.flatMap { it.values }.sortedByDescending { it.dueAt }.take(300).mapNotNull { d -> snap.pill(d.pillId)?.let { d to it } } }
  PillsTab("History") {
    if (doses.isEmpty()) item(key = "empty") { EmptyState("No doses yet. What you take, skip or miss is kept here.") }
    rowBlocks(doses, { (d, _) -> "${d.pillId}-${d.dueAt}" }, { (d, _) -> "${relativeDay(d.dueAt) ?: weekday(d.dueAt)}, ${dayText(d.dueAt)}" }) { (d, p) ->
      PillRow(
        pillName(p),
        lines = doseLines(d, p.doseUnit),
        onClick = { onOpenPill(p.id) },
        start = { PillBadge(p) },
        end = { StatusPill(d.status) },
        below = if (d.status == MISSED && p.isActive) ({ TakenLate { repo.answer(p.id, d.dueAt, TAKEN, ZoneId.systemDefault()) } }) else null,
      )
    }
  }
}

/** When a recorded dose was due and, if it was taken, when and how much. */
fun doseLines(d: Dose, unit: String): List<String> = listOfNotNull(
  "Due at ${timeText(d.dueAt)}",
  "Took ${amountText(d.amount, unit)} at ${timeText(d.at)}".takeIf { d.status == TAKEN },
)

package app.coco.pills.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.coco.core.ui.EmptyState
import app.coco.core.ui.LabelPill
import app.coco.core.ui.ListSelection
import app.coco.core.ui.Tones
import app.coco.core.ui.rowBlocks
import app.coco.pills.core.Ledger
import app.coco.pills.core.Pill
import app.coco.pills.core.State
import app.coco.pills.core.Timetable
import app.coco.pills.data.Snapshot
import java.time.ZoneId

/** Every pill with its schedule, stock and next dose; archived ones below. Holding one starts the [selection]. */
@Composable
fun PillsScreen(selection: ListSelection, onOpen: (String) -> Unit) {
  val snap = rememberSnapshot()
  val now by rememberNow()
  val (active, archived) = snap.pills.partition { it.isActive }
  PillsTab("Pills", selection = selection) {
    if (active.isEmpty()) item(key = "empty") { EmptyState(if (archived.isEmpty()) "No pills yet. Tap + to add one." else "You take no pills at the moment. Tap + to add one.") }
    rowBlocks(active, { it.id }) { PillOfList(it, snap, now, selection, onOpen) }
    rowBlocks(archived, { it.id }, { "Archived" }) { PillOfList(it, snap, now, selection, onOpen) }
  }
}

@Composable
private fun PillOfList(p: Pill, snap: Snapshot, now: Long, selection: ListSelection, onOpen: (String) -> Unit) {
  val next = if (p.isActive) remember(snap, now) { Timetable.nextDose(p, snap.records(p.id), ZoneId.systemDefault(), now) } else null
  val stock = snap.stock(p.id)
  PillRow(
    pillName(p),
    lines = listOfNotNull(
      Timetable.describe(p.schedule),
      next?.let { if (it.state == State.DUE) "Due now" else "Next: ${whenText(it.dueAt, now)}" },
      if (stock > 0) "${stockText(p, stock)} left" else "None left",
    ),
    onClick = { if (selection.active) selection.toggle(p.id) else onOpen(p.id) },
    selected = selection.tick(p.id),
    onLongClick = { selection.toggle(p.id) },
    start = { PillBadge(p) },
    end = if (Ledger.isLow(p, stock)) ({ LabelPill("Buy more", tone = Tones.Amber) }) else null,
  )
}

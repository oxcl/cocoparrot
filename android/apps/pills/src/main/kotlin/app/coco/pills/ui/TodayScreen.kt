package app.coco.pills.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.SyncRow
import app.coco.core.handover.CalendarReminders
import app.coco.core.ui.AllDone
import app.coco.core.ui.CocoCard
import app.coco.core.ui.EmptyState
import app.coco.core.ui.LabelPill
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.Tones
import app.coco.core.ui.rowGroups
import app.coco.pills.core.Ledger
import app.coco.pills.core.MISSED
import app.coco.pills.core.Occurrence
import app.coco.pills.core.Pill
import app.coco.pills.core.SKIPPED
import app.coco.pills.core.State
import app.coco.pills.core.TAKEN
import app.coco.pills.core.Timetable
import java.time.ZoneId

/** One due time of a pill, for lists. */
data class DoseRow(val pill: Pill, val occurrence: Occurrence) {
  val key get() = "${pill.id}-${occurrence.dueAt}"
}

/** What is due now, what comes later today, and what was answered today. Says so at the end when the server ended the session. */
@Composable
fun TodayScreen(account: AccountState, onOpenPill: (String) -> Unit, onAccount: () -> Unit) {
  val snap = rememberSnapshot()
  val now by rememberNow()
  val zone = ZoneId.systemDefault()
  val startOfDay = remember(now) { Timetable.zoned(Timetable.localDate(now, zone), 0, 0, zone) }
  val active = snap.pills.filter { it.isActive }
  val all = remember(snap, now) {
    active.flatMap { p ->
      Timetable.occurrences(p, snap.records(p.id), zone, now, maxOf(p.startAt, startOfDay - 86_400_000L), Timetable.endOfLocalDay(now, zone)).map { DoseRow(p, it) }
    }.sortedBy { it.occurrence.dueAt }
  }
  val due = all.filter { it.occurrence.state == State.DUE }
  val later = all.filter { it.occurrence.state == State.UPCOMING }
  val done = all.filter { it.occurrence.dueAt >= startOfDay && it.occurrence.state in listOf(State.TAKEN, State.SKIPPED, State.MISSED) }.reversed()
  val low = active.filter { Ledger.isLow(it, snap.stock(it.id)) }

  PillsTab("Today", "${weekday(now)}, ${dayText(now, now)}") {
    items(due, key = { "due-${it.key}" }) { r -> DueCard(Block, onClick = { onOpenPill(r.pill.id) }) { DueDose(r, now) } }
    items(low, key = { "low-${it.id}" }) { p ->
      val left = snap.stock(p.id)
      NoticeCard(
        if (left > 0) "Only ${stockText(p, left)} of ${p.name} left" else "No ${p.name} left", Block, text = "Time to buy more.",
        tone = Tones.Amber, icon = Icons.Outlined.ShoppingCart, action = "Add stock", onAction = { onOpenPill(p.id) },
      )
    }
    if (active.isEmpty()) item(key = "empty") { EmptyState("No pills yet. Tap + to add one. Coco Calendar rings the reminders on this phone.") }
    else if (due.isEmpty() && later.isEmpty()) item(key = "nothing") {
      val next = remember(snap, now) { active.mapNotNull { p -> Timetable.nextDose(p, snap.records(p.id), zone, now)?.let { DoseRow(p, it) } }.minByOrNull { it.occurrence.dueAt } }
      val coming = next?.let { "Next is ${it.pill.name}: ${whenText(it.occurrence.dueAt, now)}." }.orEmpty()
      if (done.isEmpty()) EmptyState("No pill is due today.\n$coming".trim()) else AllDone("No more pills today. $coming".trim())
    }
    rowGroups(later, { "later-${it.key}" }, { "Later today" }) { DoseOfToday(it, onOpenPill) }
    rowGroups(done, { "done-${it.key}" }, { "Earlier today" }) { DoseOfToday(it, onOpenPill) }
    if (account is AccountState.SignedOut && account.ended != null) item(key = "sync") {
      Box(Block.padding(top = 10.dp)) { SyncRow(CocoAuth.account, "your pills", onSetUp = onAccount, onAccount = onAccount) }
    }
  }
}

/** A dose that isn't due now: its time if it is still to come, else how it was answered. */
@Composable
private fun DoseOfToday(r: DoseRow, onOpen: (String) -> Unit) {
  val (pill, dose) = r
  val repo = rememberRepo()
  val upcoming = dose.state == State.UPCOMING
  PillRow(
    pillName(pill),
    lines = listOfNotNull(doseText(pill), pill.notes.ifBlank { null }, "Due at ${timeText(dose.dueAt)}".takeIf { !upcoming }),
    onClick = { onOpen(pill.id) },
    start = { PillBadge(pill) },
    end = { if (upcoming) Text(timeText(dose.dueAt), style = MaterialTheme.typography.titleMedium) else StatusPill(dose.state) },
    below = if (dose.state == State.MISSED) ({ TakenLate { repo.answer(pill.id, dose.dueAt, TAKEN, ZoneId.systemDefault()) } }) else null,
  )
}

@Composable
fun TakenLate(onClick: () -> Unit) = SecondaryButton(onClick, compact = true) { Text("Taken late") }

@Composable
fun StatusPill(state: State) = when (state) {
  State.TAKEN -> LabelPill("Taken", tone = Tones.Green)
  State.SKIPPED -> LabelPill("Skipped", tone = Tones.Neutral)
  State.MISSED -> LabelPill("Missed", tone = Tones.Red)
  else -> Unit
}

/** The label of a recorded dose. */
@Composable
fun StatusPill(status: String) = StatusPill(when (status) { TAKEN -> State.TAKEN; SKIPPED -> State.SKIPPED; MISSED -> State.MISSED; else -> State.DUE })

/** The card of a dose that waits for an answer: it stands out from everything else on the screen. */
@Composable
fun DueCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = CocoCard(modifier, onClick, accent = true) {
  Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
}

/** A dose waiting for an answer: what to take, large, and the three answers, Taken the largest. */
@Composable
fun ColumnScope.DueDose(r: DoseRow, now: Long) {
  val (pill, dose) = r
  val repo = rememberRepo()
  Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    PillBadge(pill, 56.dp)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(pillName(pill), style = MaterialTheme.typography.titleLarge)
      Text("Take ${doseText(pill)}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
      if (pill.notes.isNotBlank()) Text(pill.notes, style = MaterialTheme.typography.bodyLarge)
      Text("Due ${dueText(dose.dueAt, now)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    PrimaryButton({ repo.answer(pill.id, dose.dueAt, TAKEN, ZoneId.systemDefault()) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), icon = Icons.Outlined.Check) {
      Text("Taken", style = MaterialTheme.typography.titleMedium)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      SecondaryButton({ repo.answer(pill.id, dose.dueAt, SKIPPED, ZoneId.systemDefault()) }, Modifier.weight(1f)) { Text("Skip") }
      SecondaryButton({ CalendarReminders.requestSnooze(pill.id, dose.dueAt) }, Modifier.weight(1.6f)) { Text("Snooze ${pill.snoozeMin} min", textAlign = TextAlign.Center) }
    }
  }
}

/** "at 09:00, 20 min ago". */
private fun dueText(dueAt: Long, now: Long): String {
  val day = relativeDay(dueAt, now).takeIf { it != "Today" }?.let { "${it.lowercase()} " }.orEmpty()
  val minutes = (now - dueAt) / 60_000
  val ago = when {
    minutes < 1 -> ""
    minutes < 60 -> ", $minutes min ago"
    else -> ", ${minutes / 60} h ${minutes % 60} min ago"
  }
  return "${day}at ${timeText(dueAt)}$ago"
}

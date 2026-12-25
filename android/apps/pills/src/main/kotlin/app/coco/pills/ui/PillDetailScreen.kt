package app.coco.pills.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.core.ui.ActionBar
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.FormDialog
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.LabelPill
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.RowBlock
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.Tones
import app.coco.pills.core.Ledger
import app.coco.pills.core.MISSED
import app.coco.pills.core.Pill
import app.coco.pills.core.PillForm
import app.coco.pills.core.STOCK_ADJUST
import app.coco.pills.core.STOCK_REFILL
import app.coco.pills.core.STOCK_START
import app.coco.pills.core.State
import app.coco.pills.core.TAKEN
import app.coco.pills.core.Timetable
import app.coco.pills.core.amountText
import app.coco.pills.core.formatAmount
import app.coco.pills.data.SyncWorker
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** One pill: its stock (add some, count, take back a mistake), schedule, recent doses, archive and delete. */
@Composable
fun PillDetailScreen(pillId: String, onBack: () -> Unit, onEdit: () -> Unit) {
  val context = LocalContext.current
  val repo = rememberRepo()
  val snap = rememberSnapshot()
  val now by rememberNow()
  val scope = rememberCoroutineScope()
  val pill = snap.pill(pillId)
  var dialog by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(pill == null) { if (pill == null) onBack() }
  if (pill == null) return
  val zone = ZoneId.systemDefault()
  val stock = snap.stock(pillId)
  val entries = snap.stock[pillId].orEmpty().filter { !it.deleted }.sortedByDescending { it.at }
  val doses = snap.records(pillId).values.sortedByDescending { it.dueAt }.take(30)
  val next = if (pill.isActive) Timetable.nextDose(pill, snap.records(pillId), zone, now) else null

  fun change(block: () -> Unit) {
    scope.launch(Dispatchers.IO) {
      block()
      SyncWorker.request(context)
    }
  }

  when (dialog) {
    "refill" -> AmountDialog("Add to stock", "How many did you buy?", "Add", onDismiss = { dialog = null }) { n -> dialog = null; change { repo.addStock(pillId, STOCK_REFILL, n) } }
    "count" -> AmountDialog("Count", "How many are there now?", "Save", onDismiss = { dialog = null }, allowZero = true) { n -> dialog = null; change { repo.addStock(pillId, STOCK_ADJUST, n) } }
    "delete" -> ConfirmDelete("Delete ${pill.name}?", "Its doses and stock history are deleted too, on every device.", onDismiss = { dialog = null }) {
      change { repo.deletePill(pillId) }
    }
  }

  FormScaffold(pill.name, onBack, bottomBar = { ActionBar { PrimaryButton(onEdit, Modifier.fillMaxWidth(), icon = Icons.Outlined.Edit) { Text("Edit") } } }) {
    PaddedCard {
      Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PillBadge(pill, 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(doseText(pill), style = MaterialTheme.typography.titleLarge)
          if (pill.strength.isNotBlank()) Text(pill.strength)
          Text(Timetable.describe(pill.schedule))
          if (pill.notes.isNotBlank()) Text(pill.notes, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
    if (!pill.isActive) NoticeCard("Archived", text = "Since ${dayText(pill.archivedAt!!)}. It has no reminders.", tone = Tones.Neutral, icon = Icons.Outlined.Inventory2)
    next?.let { NoticeCard(if (it.state == State.DUE) "Due now" else "Next dose", text = whenText(it.dueAt, now), icon = Icons.Outlined.Alarm) }
    StockCard(pill, stock, onAdd = { dialog = "refill" }, onCount = { dialog = "count" })

    if (entries.isNotEmpty()) {
      SectionHeading("Stock history")
      RowBlock(entries) { e ->
        PillRow(
          AnnotatedString(when (e.kind) { STOCK_START -> "Started with"; STOCK_REFILL -> "Added"; else -> "Counted" }),
          lines = listOf(whenText(e.at, now)),
          end = { Text((if (e.delta > 0 && e.kind != STOCK_START) "+" else "") + formatAmount(e.delta), style = MaterialTheme.typography.titleMedium) },
          below = if (e.kind != STOCK_START) ({ SecondaryButton({ change { repo.removeStock(e.id) } }, compact = true) { Text("Undo") } }) else null,
        )
      }
    }
    SectionHeading("Recent doses")
    if (doses.isEmpty()) SettingsNote("Nothing yet.", modifier = Modifier.padding(horizontal = 4.dp))
    else RowBlock(doses) { d ->
      PillRow(
        AnnotatedString(whenText(d.dueAt, now)),
        lines = doseLines(d, pill.doseUnit).drop(1),
        end = { StatusPill(d.status) },
        below = if (d.status == MISSED && pill.isActive) ({ TakenLate { repo.answer(pillId, d.dueAt, TAKEN, zone) } }) else null,
      )
    }
    SectionHeading(if (pill.isActive) "No longer taking it?" else "Taking it again?")
    PaddedCard {
      SettingsNote(if (pill.isActive) "Archive it to stop the reminders and keep its history." else "Bring it back and its reminders start again.")
      ChipRow {
        SecondaryButton({ change { repo.setArchived(pillId, pill.isActive) } }) { Text(if (pill.isActive) "Archive" else "Bring back") }
        SecondaryButton({ dialog = "delete" }, danger = true) { Text("Delete") }
      }
    }
  }
}

/** How many are left, how long they last, and the two ways to correct it. */
@Composable
private fun StockCard(pill: Pill, stock: Double, onAdd: () -> Unit, onCount: () -> Unit) = PaddedCard {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Text("In stock", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (Ledger.isLow(pill, stock)) LabelPill("Time to buy more", tone = Tones.Amber)
    }
    Text(stockText(pill, stock), style = MaterialTheme.typography.displaySmall)
    val days = remember(pill) { PillForm.of(pill) }.daysOf(stock)
    if (days != null) SettingsNote("Lasts $days at this dose.")
    pill.restockThreshold?.let { SettingsNote("Reminds you to buy more at ${amountText(it, pill.doseUnit)}.") } ?: SettingsNote("Archived by itself when the last one is taken.")
  }
  Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    SecondaryButton(onAdd, Modifier.weight(1f)) { Text("Add stock") }
    SecondaryButton(onCount, Modifier.weight(1f)) { Text("Count") }
  }
}

@Composable
private fun AmountDialog(title: String, label: String, confirm: String, onDismiss: () -> Unit, allowZero: Boolean = false, onConfirm: (Double) -> Unit) {
  var text by remember { mutableStateOf("") }
  val value = text.replace(',', '.').toDoubleOrNull()?.takeIf { if (allowZero) it >= 0 else it > 0 }
  FormDialog(title, confirm, { onConfirm(value!!) }, onDismiss, enabled = value != null) {
    CocoTextField(text, { text = it }, label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
  }
}

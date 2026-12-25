package app.coco.pills.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.core.alarm.AlarmNumberFields
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.AlarmStylePicker
import app.coco.core.alarm.label
import app.coco.core.network.CocoJson
import app.coco.core.ui.ActionBar
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.Inset
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.StepProgress
import app.coco.core.ui.Stepper
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.TimeDialog
import app.coco.core.ui.Tones
import app.coco.pills.core.FORMS
import app.coco.pills.core.Frequency
import app.coco.pills.core.Pill
import app.coco.pills.core.PillForm
import app.coco.pills.core.Schedule
import app.coco.pills.core.Step
import app.coco.pills.core.amountText
import app.coco.pills.core.formatAmount
import app.coco.pills.core.unitText
import app.coco.pills.data.SyncWorker
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val formSaver = Saver<PillForm, String>(
  save = { CocoJson.encodeToString(PillForm.serializer(), it) },
  restore = { CocoJson.decodeFromString(PillForm.serializer(), it) },
)

/**
 * Adding a pill, one question at a time (name, dose, how often, when, supply, reminder), ending in a review. Changing a
 * pill opens the review, and a tap on a line there goes to that step alone (and back).
 */
@Composable
fun PillWizardScreen(pillId: String?, onBack: () -> Unit) {
  val context = LocalContext.current
  val repo = rememberRepo()
  val scope = rememberCoroutineScope()
  val existing = remember(pillId) { pillId?.let { repo.state.value.pill(it) } }
  val zone = remember { ZoneId.systemDefault() }
  var f by rememberSaveable(stateSaver = formSaver) { mutableStateOf(existing?.let(PillForm::of) ?: PillForm()) }
  var step by rememberSaveable { mutableStateOf(if (existing != null) Step.REVIEW else Step.WHAT) }
  var fromReview by rememberSaveable { mutableStateOf(false) }
  var thresholdTouched by rememberSaveable { mutableStateOf(existing != null) }
  var error by remember { mutableStateOf<String?>(null) }
  val isNew = existing == null

  fun go(to: Step) {
    error = null
    if (to == Step.SUPPLY && !thresholdTouched) f = f.copy(threshold = formatAmount(f.suggestedThreshold()))
    step = to
  }

  fun next() {
    f.problem(step, existing)?.let { error = it; return }
    val following = Step.entries[step.ordinal + 1]
    if (fromReview && following.group != step.group) {
      fromReview = false
      go(Step.REVIEW)
    } else {
      go(following)
    }
  }

  fun back() {
    val previous = Step.entries[step.ordinal - 1]
    if (fromReview && previous.group == step.group) go(previous) else if (fromReview) { fromReview = false; go(Step.REVIEW) } else go(previous)
  }

  fun change(to: Step) {
    fromReview = true
    go(to)
  }

  fun save() {
    f.firstProblem(existing)?.let { (s, message) ->
      fromReview = false
      go(s)
      error = message
      return
    }
    val r = f.toPill(existing, zone, System.currentTimeMillis()) as PillForm.Result.Ok
    scope.launch(Dispatchers.IO) {
      if (existing == null) repo.createPill(r.pill, r.startStock, r.takeFirstNow) else repo.updatePill(r.pill, zone)
      SyncWorker.request(context)
    }
    onBack()
  }

  val canStepBack = step != Step.WHAT && !(existing != null && step == Step.REVIEW)
  BackHandler(enabled = canStepBack) { back() }

  Scaffold(
    modifier = Modifier.imePadding(),
    topBar = {
      CocoTopBar(if (isNew) "New pill" else "Change ${existing!!.name}", onBack = { if (canStepBack) back() else onBack() })
    },
    bottomBar = {
      ActionBar {
        if (canStepBack) SecondaryButton({ back() }, Modifier.weight(1f)) { Text("Back") }
        val label = when {
          step == Step.REVIEW -> if (isNew) "Add pill" else "Save"
          fromReview && Step.entries[step.ordinal + 1].group != step.group -> "Done"
          else -> "Next"
        }
        PrimaryButton({ if (step == Step.REVIEW) save() else next() }, Modifier.weight(2f)) { Text(label) }
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      if (isNew) StepProgress(step.ordinal + 1, Step.entries.size, Modifier.padding(horizontal = 16.dp))
      AnimatedContent(
        targetState = step,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
          val forward = targetState.ordinal >= initialState.ordinal
          (slideInHorizontally(tween(220)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(220))) togetherWith
            (slideOutHorizontally(tween(220)) { if (forward) -it / 4 else it / 4 } + fadeOut(tween(120)))
        },
        label = "step",
      ) { s ->
        val scroll = rememberScrollState()
        // What is wrong stands under the questions, which can be out of sight.
        LaunchedEffect(error) {
          if (error != null) {
            withFrameNanos {}
            scroll.animateScrollTo(scroll.maxValue)
          }
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
          val onChange: (PillForm) -> Unit = { f = it; error = null }
          Text(s.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
          if (s == Step.REVIEW) SettingsNote("Tap a line to change it.")
          when (s) {
            Step.WHAT -> WhatStep(f, isNew, onChange)
            Step.DOSE -> DoseStep(f, onChange)
            Step.FREQUENCY -> FrequencyStep(f, onChange)
            Step.WHEN -> WhenStep(f, existing, zone, onChange)
            Step.SUPPLY -> SupplyStep(f, existing, onChange) { thresholdTouched = true }
            Step.REMINDER -> ReminderStep(f, onChange)
            Step.REVIEW -> ReviewStep(f, existing, zone, ::change)
          }
          error?.let { NoticeCard(it, tone = Tones.Red) }
        }
      }
    }
  }
}

// ---------- Steps ----------

@Composable
private fun WhatStep(f: PillForm, isNew: Boolean, onChange: (PillForm) -> Unit) {
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { if (isNew) focus.requestFocus() }
  Field(f.name, { onChange(f.copy(name = it)) }, "Name", Modifier.focusRequester(focus), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
  Field(f.strength, { onChange(f.copy(strength = it)) }, "Strength (optional)", placeholder = "1000 IU, 20 mg …")
  SectionHeading("What kind is it?")
  ChipRow { FORMS.forEach { form -> ChoiceChip(form.replaceFirstChar(Char::titlecase), f.form == form, onClick = { onChange(f.withForm(form)) }) } }
  if (f.form == "other") {
    Field(f.doseUnit, { onChange(f.copy(doseUnit = it)) }, "What is one dose called?", placeholder = "scoop, patch, puff …")
  }
  SectionHeading("Its colour and icon")
  PaddedCard {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
      PillBadge(f.color, f.icon, 56.dp)
      SettingsNote("They mark it in the lists and on the reminder.", modifier = Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      PillForm.COLORS.forEachIndexed { i, c ->
        val on = f.color == c
        Box(
          Modifier.weight(1f).aspectRatio(1f).clip(CircleShape).background(parseColor(c))
            .selectable(on, role = Role.RadioButton) { onChange(f.copy(color = c)) }.semantics { contentDescription = "Colour ${i + 1}" },
          contentAlignment = Alignment.Center,
        ) { if (on) Icon(Icons.Outlined.Check, null, tint = Color.White) }
      }
    }
    HorizontalDivider()
    PillForm.ICONS.chunked(6).forEach { row ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        row.forEach { i ->
          val on = f.icon == i
          Box(
            Modifier.weight(1f).height(48.dp).clip(MaterialTheme.shapes.medium)
              .then(if (on) Modifier.background(MaterialTheme.colorScheme.primaryContainer).border(1.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium) else Modifier)
              .selectable(on, role = Role.RadioButton) { onChange(f.copy(icon = i)) },
            contentAlignment = Alignment.Center,
          ) { Text(i, style = MaterialTheme.typography.headlineSmall) }
        }
      }
    }
  }
}

@Composable
private fun DoseStep(f: PillForm, onChange: (PillForm) -> Unit) {
  PaddedCard { Stepper(f.doseAmount, { onChange(f.copy(doseAmount = it)) }, step = PillForm.amountStep(f.form), min = 0.5, max = 100.0, unit = unitText(f.dose ?: 1.0, f.doseUnit)) }
  SectionHeading("Anything to remember when you take it?")
  Field(f.notes, { onChange(f.copy(notes = it)) }, "Notes (optional)", placeholder = "With food, with water …", singleLine = false)
  SettingsNote("Notes show with the reminder.")
}

@Composable
private fun FrequencyStep(f: PillForm, onChange: (PillForm) -> Unit) {
  ChoiceCard("Every day", "At the same time or times each day. Most medicines and supplements.", f.frequency == Frequency.DAILY, { onChange(f.copy(frequency = Frequency.DAILY)) })
  ChoiceCard(
    "Every few days, weeks or months", "For a weekly tablet, or something like a monthly vitamin D.", f.frequency == Frequency.REPEAT,
    onClick = { onChange(f.copy(frequency = Frequency.REPEAT)) },
  ) {
    ChipRow {
      listOf("Every 2 days" to ("2" to "day"), "Weekly" to ("1" to "week"), "Every 2 weeks" to ("2" to "week"), "Monthly" to ("1" to "month")).forEach { (label, v) ->
        ChoiceChip(label, f.every == v.first && f.unit == v.second, onClick = { onChange(f.copy(every = v.first, unit = v.second)) })
      }
    }
    SettingsNote("Or set it yourself:")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Every")
      Stepper(f.every, { onChange(f.copy(every = it)) }, step = 1.0, min = 1.0, max = 365.0, unit = "")
    }
    ChipRow { listOf("day", "week", "month").forEach { u -> ChoiceChip(if (f.every == "1") u else u + "s", f.unit == u, onClick = { onChange(f.copy(unit = u)) }) } }
  }
  ChoiceCard("Every few hours", "For a cold or an antibiotic, when doses must be spaced out by hours.", f.frequency == Frequency.HOURS, { onChange(f.copy(frequency = Frequency.HOURS)) })
}

@Composable
private fun WhenStep(f: PillForm, existing: Pill?, zone: ZoneId, onChange: (PillForm) -> Unit) {
  val now = System.currentTimeMillis()
  var picking by remember { mutableStateOf<String?>(null) }
  picking?.let { which ->
    TimeDialog(if (which == "first") "First dose at" else "Add a time", onDismiss = { picking = null }) { hh, mm ->
      val t = PillForm.clock(hh, mm)
      picking = null
      if (which == "first") onChange(f.copy(firstAt = t)) else onChange(f.copy(times = (f.times + t).distinct().sorted()))
    }
  }

  if (f.frequency == Frequency.HOURS) {
    SectionHeading("How many hours between doses?")
    Stepper(f.intervalEvery, { onChange(f.copy(intervalEvery = it)) }, step = 1.0, min = 1.0, max = if (f.intervalUnit == "hours") 168.0 else 10080.0, unit = f.intervalUnit, whole = true)
    ChipRow {
      listOf("4", "6", "8", "12").forEach { h -> ChoiceChip("$h h", f.intervalEvery == h && f.intervalUnit == "hours", onClick = { onChange(f.copy(intervalEvery = h, intervalUnit = "hours")) }) }
      ChoiceChip("Minutes", f.intervalUnit == "minutes", onClick = { onChange(f.copy(intervalUnit = if (f.intervalUnit == "minutes") "hours" else "minutes")) })
    }
    SectionHeading("Count the time from …")
    ChoiceCard("When I take it", "Take it late and the next one moves later too, so doses stay spaced out. Best for a cold or antibiotic.", f.intervalFrom == "taken", { onChange(f.copy(intervalFrom = "taken")) })
    ChoiceCard("The clock", "Fixed times that never move, however late you take one.", f.intervalFrom == "clock", { onChange(f.copy(intervalFrom = "clock")) })
    SectionHeading("First dose")
    val keep = existing?.schedule is Schedule.Interval
    when {
      existing == null -> ChoiceCard("I take the first one now", "It counts as taken. The next reminder comes in ${gap(f)}.", f.firstAt.isBlank(), { onChange(f.copy(firstAt = "")) })
      keep -> ChoiceCard("Keep the start as it is", "The schedule carries on from where it is.", f.firstAt.isBlank(), { onChange(f.copy(firstAt = "")) })
      else -> ChoiceCard("Start now", "The first reminder comes straight away.", f.firstAt.isBlank(), { onChange(f.copy(firstAt = "")) })
    }
    ChoiceCard("At a set time", if (f.firstAt.isBlank()) "The first reminder, today or tomorrow if it has passed." else "At ${f.firstAt}, today or tomorrow if it has passed.", f.firstAt.isNotBlank(), { picking = "first" })
    if (f.firstAt.isNotBlank()) SecondaryButton({ picking = "first" }) { Text("Change the time (${f.firstAt})") }
  } else {
    SectionHeading(if (f.frequency == Frequency.DAILY) "At what times of the day?" else "At what time of the day?")
    ChipRow {
      PillForm.TIME_PRESETS.forEach { (label, t) -> ChoiceChip("$label $t", t in f.times, onClick = { onChange(f.copy(times = if (t in f.times) f.times - t else (f.times + t).sorted())) }) }
      f.times.filter { t -> PillForm.TIME_PRESETS.none { it.second == t } }.forEach { t -> ChoiceChip(t, true, onClick = { onChange(f.copy(times = f.times - t)) }) }
      ChoiceChip("Other time …", false, onClick = { picking = "time" })
    }
    SettingsNote("Tap a time again to remove it.")
    if (f.frequency == Frequency.REPEAT && existing == null) {
      SectionHeading("Start")
      ChipRow {
        ChoiceChip("Today", !f.startTomorrow, onClick = { onChange(f.copy(startTomorrow = false)) })
        ChoiceChip("Tomorrow", f.startTomorrow, onClick = { onChange(f.copy(startTomorrow = true)) })
      }
    }
  }

  val doses = f.upcoming(existing, zone, now)
  if (doses.isNotEmpty()) {
    Inset("Your next doses", tone = Tones.Green) {
      if (f.takesFirstNow(existing)) SettingsNote("The first one you take now.")
      doses.forEach { Text(whenText(it, now), style = MaterialTheme.typography.titleMedium) }
      if (f.frequency == Frequency.HOURS && f.intervalFrom == "taken") SettingsNote("After that, ${gap(f)} after each dose you take.")
    }
  }
}

/** The time between two doses: "8 hours", "1 hour". */
private fun gap(f: PillForm) = "${f.intervalEvery} ${if (f.intervalEvery == "1") f.intervalUnit.removeSuffix("s") else f.intervalUnit}"

@Composable
private fun SupplyStep(f: PillForm, existing: Pill?, onChange: (PillForm) -> Unit, thresholdEdited: () -> Unit) {
  SectionHeading("Is this for a while, or for good?")
  ChoiceCard("Ongoing", "A supplement or daily medicine. I'll remind you to buy more when you run low.", f.ongoing, { onChange(f.copy(ongoing = true)) })
  ChoiceCard("For a while", "A course, like antibiotics or something for a cold. It's archived when the last one is taken.", !f.ongoing, { onChange(f.copy(ongoing = false)) })

  if (existing == null) {
    val counted = "Number of ${unitText(2.0, f.doseUnit)}"
    SectionHeading("How many do you have now?")
    Field(
      f.stock, { onChange(f.copy(stock = it)) },
      if (f.takesFirstNow(existing)) "$counted, before the first one" else counted,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    f.daysOf(f.stock.replace(',', '.').toDoubleOrNull())?.let { SettingsNote("That lasts $it at this dose.") }
  } else {
    SettingsNote("To change how many you have, use Add stock or Count on the pill's page.")
  }
  if (f.ongoing) {
    SectionHeading("Remind me to buy more when …")
    Field(
      f.threshold, { thresholdEdited(); onChange(f.copy(threshold = it)) },
      "This many are left",
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    f.daysOf(f.threshold.replace(',', '.').toDoubleOrNull())?.let { SettingsNote("That's $it of supply at this dose. The reminder repeats every day until you add stock.") }
  } else {
    SettingsNote("Only a dose you mark as taken uses up the stock. Skipped and missed doses don't.")
  }
}

@Composable
private fun ReminderStep(f: PillForm, onChange: (PillForm) -> Unit) {
  var tune by remember { mutableStateOf(false) }
  AlarmStylePicker(f.rule) { onChange(f.copy(rule = it)) }
  if (f.rule.style != AlarmStyle.ALARM) PaddedCard {
    SwitchRow(
      "Use a loud alarm at night", f.nightAlarm, { onChange(f.copy(nightAlarm = it)) },
      note = "From 22:00 to 07:00 it rings as an alarm instead, so it wakes you.",
    )
  }
  PaddedCard {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("Fine-tune", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
      TextButton(onClick = { tune = !tune }) { Text(if (tune) "Hide" else "Change") }
    }
    if (!tune) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { reminderFacts(f).forEach { SettingsNote(it) } }
    else {
      AlarmNumberFields(f.rule) { onChange(f.copy(rule = it)) }
      Labeled("Count it as missed after") { Stepper(f.missedAfterMin, { onChange(f.copy(missedAfterMin = it)) }, step = 15.0, min = 1.0, max = 1440.0, unit = "min", whole = true) }
      SettingsNote("Or when the next dose is due, whichever comes first. You can still mark a missed dose as taken later.")
    }
  }
}

/** The reminder's details, a line each. */
private fun reminderFacts(f: PillForm): List<String> = listOfNotNull(
  "A loud alarm at night".takeIf { f.nightAlarm && f.rule.style != AlarmStyle.ALARM },
  "Snooze for ${f.rule.snoozeMin} minutes",
  "Repeats every ${f.rule.nagEveryMin} minutes, up to ${f.rule.nagMax} times".takeIf { f.rule.style != AlarmStyle.NOTIFICATION },
  "Missed after ${f.missedAfterMin} minutes",
)

@Composable
private fun ReviewStep(f: PillForm, existing: Pill?, zone: ZoneId, change: (Step) -> Unit) {
  val now = System.currentTimeMillis()
  CocoCard {
    ReviewRow("Pill", listOfNotNull(f.name.trim(), f.strength.trim().ifBlank { null }, f.form.replaceFirstChar(Char::titlecase)), Step.WHAT, change) { PillBadge(f.color, f.icon) }
    HorizontalDivider()
    ReviewRow("Dose", listOfNotNull(f.dose?.let { amountText(it, f.doseUnit) }, f.notes.trim().ifBlank { null }), Step.DOSE, change)
    HorizontalDivider()
    val doses = f.upcoming(existing, zone, now)
    ReviewRow("When", listOf(f.describeSchedule(existing, zone, now) ?: "Not set") + doses.mapIndexed { i, d -> (if (i == 0) "Next: " else "Then: ") + whenText(d, now) }, Step.FREQUENCY, change)
    HorizontalDivider()
    ReviewRow(
      "Supply",
      listOfNotNull(
        "${f.stock} ${unitText(f.stock.replace(',', '.').toDoubleOrNull() ?: 1.0, f.doseUnit)} now".takeIf { existing == null },
        if (f.ongoing) "Remind me at ${f.threshold} left" else "For a while: ends when they run out",
      ),
      Step.SUPPLY, change,
    )
    HorizontalDivider()
    ReviewRow("Reminder", listOf(f.rule.style.label) + reminderFacts(f), Step.REMINDER, change)
  }
}

/** One answer of the form: the first of [lines] is the answer, the others its details. */
@Composable
private fun ReviewRow(label: String, lines: List<String>, step: Step, change: (Step) -> Unit, start: (@Composable () -> Unit)? = null) =
  Row(
    Modifier.fillMaxWidth().clickable { change(step) }.padding(horizontal = 16.dp, vertical = 13.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    start?.invoke()
    Column(Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(lines.first(), style = MaterialTheme.typography.titleMedium)
      lines.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  }

/** A form's field, white with its label. */
@Composable
private fun Field(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  modifier: Modifier = Modifier,
  placeholder: String? = null,
  singleLine: Boolean = true,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) = CocoTextField(
  value, onValueChange, modifier.fillMaxWidth(),
  label = { Text(label) }, placeholder = placeholder?.let { { Text(it) } }, singleLine = singleLine, keyboardOptions = keyboardOptions,
)

/** A setting whose value is a [Stepper]. */
@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
  Text(label, style = MaterialTheme.typography.titleSmall)
  content()
}

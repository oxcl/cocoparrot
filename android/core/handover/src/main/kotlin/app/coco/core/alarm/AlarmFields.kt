package app.coco.core.alarm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import app.coco.core.ui.ChoiceCard
import app.coco.core.ui.Stepper

/** A style's name, the same on every screen. */
val AlarmStyle.label: String
  get() = when (this) {
    AlarmStyle.ALARM -> "Loud alarm"
    AlarmStyle.NAG -> "Notification that nags"
    AlarmStyle.NOTIFICATION -> "One notification"
  }

/** The three styles, each with what it does. */
@Composable
fun AlarmStylePicker(rule: AlarmRule, onChange: (AlarmRule) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    for (style in listOf(AlarmStyle.ALARM, AlarmStyle.NAG, AlarmStyle.NOTIFICATION)) {
      val text = when (style) {
        AlarmStyle.ALARM -> "Rings and opens over the lock screen until you answer. For what you must not miss."
        AlarmStyle.NAG -> "A notification that comes back every ${rule.nagEveryMin} minutes until you answer."
        AlarmStyle.NOTIFICATION -> "A single quiet notification, no repeats."
      }
      ChoiceCard(style.label, text, rule.style == style, onClick = { onChange(rule.copy(style = style)) })
    }
  }
}

/** The snooze time and, for the styles that repeat, how often and how many times. */
@Composable
fun AlarmNumberFields(rule: AlarmRule, onChange: (AlarmRule) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    NumberField("Snooze for", rule.snoozeMin, AlarmRule.SNOOZE_MIN, step = 5, unit = "min") { onChange(rule.copy(snoozeMin = it)) }
    if (rule.style != AlarmStyle.NOTIFICATION) {
      NumberField("Repeat every", rule.nagEveryMin, AlarmRule.NAG_EVERY_MIN, step = 5, unit = "min") { onChange(rule.copy(nagEveryMin = it)) }
      NumberField("Repeat up to", rule.nagMax, AlarmRule.NAG_MAX, step = 1, unit = "times") { onChange(rule.copy(nagMax = it)) }
    }
  }
}

/** A labelled whole number in [range]. What is typed counts as soon as it is one; anything else goes back on leaving. */
@Composable
private fun NumberField(label: String, value: Int, range: IntRange, step: Int, unit: String, onChange: (Int) -> Unit) {
  var text by remember(value) { mutableStateOf(value.toString()) }
  Column(Modifier.onFocusChanged { if (!it.hasFocus) text = value.toString() }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    Stepper(
      text,
      { typed ->
        val digits = typed.take(6)
        val number = digits.toIntOrNull()?.coerceAtMost(range.last)
        text = if (number == range.last) number.toString() else digits
        if (number != null && number in range) onChange(number)
      },
      step = step.toDouble(), min = range.first.toDouble(), max = range.last.toDouble(), unit = unit, whole = true, label = label,
    )
  }
}

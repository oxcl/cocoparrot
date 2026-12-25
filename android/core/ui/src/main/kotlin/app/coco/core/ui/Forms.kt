package app.coco.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp

/** A number between − and +, each tap a [step] within [min] to [max]; it can be typed too. [whole] numbers only. [label]: what is counted, for a screen reader. */
@Composable
fun Stepper(value: String, onChange: (String) -> Unit, step: Double, min: Double, max: Double, unit: String = "", whole: Boolean = false, label: String = unit) {
  fun bump(by: Double) {
    val now = value.trim().replace(',', '.').toDoubleOrNull() ?: min
    onChange((now + by).coerceIn(min, max).toBigDecimal().stripTrailingZeros().toPlainString())
  }
  fun named(button: String) = if (label.isBlank()) button else "$button: $label"
  // Room for four digits at the phone's font size.
  val field = max(56.dp, with(LocalDensity.current) { 52.sp.toDp() })
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(
      Modifier.border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), MaterialTheme.shapes.medium).padding(2.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton({ bump(-step) }) { Icon(Icons.Outlined.Remove, named("Less"), tint = MaterialTheme.colorScheme.primary) }
      BasicTextField(
        value, { onChange(if (whole) it.filter(Char::isDigit) else it) },
        Modifier.width(field),
        textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface),
        singleLine = true,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal),
      )
      IconButton({ bump(step) }) { Icon(Icons.Outlined.Add, named("More"), tint = MaterialTheme.colorScheme.primary) }
    }
    if (unit.isNotBlank()) Text(unit, style = MaterialTheme.typography.bodyLarge)
  }
}

/** Where one is in a form of several steps: "Step 2 of 7" over a bar that fills up. */
@Composable
fun StepProgress(step: Int, steps: Int, modifier: Modifier = Modifier) {
  val done by animateFloatAsState(step.toFloat() / steps, label = "steps")
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Step $step of $steps", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LinearProgressIndicator(
      { done }, Modifier.fillMaxWidth().height(6.dp),
      trackColor = MaterialTheme.colorScheme.surfaceVariant, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
    )
  }
}

/** Picks a time of day (24 hours). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(title: String, onDismiss: () -> Unit, onPicked: (hour: Int, minute: Int) -> Unit) {
  val state = rememberTimePickerState(is24Hour = true)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { TimePicker(state) },
    confirmButton = { PrimaryButton({ onPicked(state.hour, state.minute) }) { Text("OK") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

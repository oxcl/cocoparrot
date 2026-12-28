package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * The text field of every form: white with a thin border, on the page as on a card. One for longer text ([minLines] over 1)
 * can be spoken into where the app has a microphone.
 */
@Composable
fun CocoTextField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  readOnly: Boolean = false,
  textStyle: TextStyle = LocalTextStyle.current,
  label: (@Composable () -> Unit)? = null,
  placeholder: (@Composable () -> Unit)? = null,
  trailingIcon: (@Composable () -> Unit)? = null,
  supportingText: (@Composable () -> Unit)? = null,
  isError: Boolean = false,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  singleLine: Boolean = false,
  maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
  minLines: Int = 1,
) {
  val dictation = if (minLines > 1 && enabled && !readOnly && trailingIcon == null) rememberDictation(value, onValueChange) else null
  OutlinedTextField(
    value, { dictation?.cancel(); onValueChange(it) }, modifier, enabled, readOnly || dictation?.waves == true, textStyle,
    label = label, placeholder = placeholder, isError = isError,
    trailingIcon = trailingIcon ?: dictation?.takeIf { !it.waves }?.let { { MicrophoneButton(it) } },
    supportingText = dictation?.takeIf { it.waves }?.let { { VoiceWaveRow(it) } } ?: supportingText,
    visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
    singleLine = singleLine, maxLines = maxLines, minLines = minLines,
    shape = MaterialTheme.shapes.medium, colors = fieldColors(),
  )
}

/** The same for a form that needs to know what is selected in the text. */
@Composable
fun CocoTextField(
  value: TextFieldValue,
  onValueChange: (TextFieldValue) -> Unit,
  modifier: Modifier = Modifier,
  label: (@Composable () -> Unit)? = null,
  supportingText: (@Composable () -> Unit)? = null,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  minLines: Int = 1,
) = OutlinedTextField(
  value, onValueChange, modifier,
  label = label, supportingText = supportingText, visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, minLines = minLines,
  shape = MaterialTheme.shapes.medium, colors = fieldColors(),
)

@Composable
private fun fieldColors(): TextFieldColors = CocoTheme.colors.card.let { card ->
  OutlinedTextFieldDefaults.colors(focusedContainerColor = card, unfocusedContainerColor = card, disabledContainerColor = card, errorContainerColor = card)
}

/** A setting that is on or off, with an optional [note] under its title. The whole row can be tapped. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, note: String? = null) =
  ToggleRow(title, note, checked, onCheckedChange, Role.Switch, modifier) { Switch(checked, onCheckedChange = null, modifier = Modifier.padding(vertical = 8.dp)) }

/** One of several things that can be ticked, with a [note] under it. The whole row ticks it. */
@Composable
fun CheckRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, note: String? = null, enabled: Boolean = true) =
  ToggleRow(title, note, checked, onCheckedChange, Role.Checkbox, modifier, enabled) { Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(vertical = 12.dp)) }

@Composable
private fun ToggleRow(title: String, note: String?, checked: Boolean, onChange: (Boolean) -> Unit, role: Role, modifier: Modifier, enabled: Boolean = true, control: @Composable () -> Unit) {
  Row(
    modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = role, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Text(title)
      if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    control()
  }
}

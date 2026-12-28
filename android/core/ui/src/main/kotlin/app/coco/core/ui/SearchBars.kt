package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The search field: a pill with a thin border. At the top it clears the status bar; at the bottom ([atBottom]) it does not. */
@Composable
fun SearchBarFrame(modifier: Modifier = Modifier, atBottom: Boolean = false, side: Dp = 12.dp, content: @Composable RowScope.() -> Unit) {
  Surface(
    shape = CircleShape,
    color = CocoTheme.colors.card,
    border = BorderStroke(1.dp, CocoTheme.colors.divider),
    modifier = modifier
      .then(if (atBottom) Modifier else Modifier.statusBarsPadding())
      .padding(horizontal = side, vertical = 8.dp)
      .fillMaxWidth()
      .heightIn(min = 52.dp),
  ) {
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, content = content)
  }
}

/**
 * The bar with the query typed or spoken into it. [onSubmit] is the keyboard's search key. With a query, a clear button
 * replaces [trailing].
 */
@Composable
fun SearchInputBar(
  query: String,
  onQueryChange: (String) -> Unit,
  placeholder: String,
  leading: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  onSubmit: () -> Unit = {},
  onClear: () -> Unit = { onQueryChange("") },
  focusRequester: FocusRequester? = null,
  atBottom: Boolean = false,
  side: Dp = 12.dp,
  trailing: @Composable () -> Unit = {},
) {
  // Speech comes as sentences; a search has no use for the full stop.
  val dictation = rememberDictation(query) { onQueryChange(it.trimEnd('.', '!', '?', '؟', '。', '।', '։', ' ')) }
  SearchBarFrame(modifier, atBottom, side) {
    if (dictation?.waves == true) {
      VoiceWave(dictation)
      return@SearchBarFrame
    }
    leading()
    Box(Modifier.weight(1f).padding(start = 4.dp)) {
      if (query.isEmpty()) {
        Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
      }
      BasicTextField(
        value = query,
        onValueChange = { dictation?.cancel(); onQueryChange(it) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        modifier = Modifier.fillMaxWidth().then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
      )
    }
    if (dictation != null) MicrophoneButton(dictation, afresh = true)
    if (query.isNotEmpty()) {
      IconButton(onClick = { dictation?.cancel(); onClear() }) { Icon(Icons.Outlined.Close, "Clear search") }
    } else {
      trailing()
    }
  }
}

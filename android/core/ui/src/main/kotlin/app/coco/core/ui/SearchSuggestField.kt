package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.List
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.coco.core.items.TextFold
import kotlinx.coroutines.flow.map

/** [text] with every place a word of [query] matches in bold (accents and case ignored, like the search engine does). */
@Composable
fun highlightedMatches(text: String, query: String): AnnotatedString {
  val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map(TextFold::normalize)
  return highlighted(text, TextFold.highlights(text, words), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer)
}

/**
 * A text field that offers [suggestions] for what is typed in a list floating over the content below (it doesn't push
 * anything down and the keyboard stays up; above the field when the keyboard leaves no room below). Each row shows [title] with the matches of [value] in bold, and an
 * optional [subtitle]. Give an empty list to hide it; the caller decides what the suggestions are (a search of
 * contacts, of places, of past entries…) and what [onSelect] does. Long text wraps, but has no line breaks of its own.
 * [error] says under the field what is wrong.
 */
@Composable
fun <T> SearchSuggestField(
  value: String,
  onValueChange: (String) -> Unit,
  suggestions: List<T>,
  onSelect: (T) -> Unit,
  title: (T) -> String,
  modifier: Modifier = Modifier,
  label: String? = null,
  subtitle: ((T) -> String?)? = null,
  error: String? = null,
) {
  var widthPx by remember { mutableIntStateOf(0) }
  Column(modifier.fillMaxWidth()) {
    Box {
      CocoTextField(
        value,
        { onValueChange(it.replace('\n', ' ')) },
        label = label?.let { { Text(it) } },
        isError = error != null,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().onSizeChanged { widthPx = it.width },
      )
      if (suggestions.isNotEmpty() && widthPx > 0) {
        Popup(BelowOrAbove, properties = PopupProperties(focusable = false)) {
          Surface(
            Modifier.width(with(LocalDensity.current) { widthPx.toDp() }),
            shape = MaterialTheme.shapes.medium,
            color = CocoTheme.colors.card,
            border = BorderStroke(1.dp, CocoTheme.colors.divider),
            shadowElevation = 6.dp,
          ) {
            Column {
              suggestions.forEachIndexed { i, s ->
                if (i > 0) HorizontalDivider()
                Column(Modifier.fillMaxWidth().clickable { onSelect(s) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                  Text(highlightedMatches(title(s), value))
                  subtitle?.invoke(s)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
              }
            }
          }
        }
      }
    }
    if (error != null) Text(error, Modifier.padding(start = 16.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
  }
}

/** Below the field, or above it when it would reach under the keyboard: the window ends where the keyboard begins. */
internal object BelowOrAbove : PopupPositionProvider {
  override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
    val above = anchorBounds.top - popupContentSize.height
    val fitsBelow = anchorBounds.bottom + popupContentSize.height <= windowSize.height
    return IntOffset(anchorBounds.left, if (fitsBelow || above < 0) anchorBounds.bottom else above)
  }
}

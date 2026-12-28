package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * Something the person should know, on a pale card with the button that settles it: in the accent's tint, or in a [tone]
 * when it warns (amber) or says that something is wrong (red). [points] are a list with bullets under the [text].
 */
@Composable
fun NoticeCard(
  title: String,
  modifier: Modifier = Modifier,
  text: String? = null,
  points: List<String> = emptyList(),
  tone: Tone? = null,
  icon: ImageVector? = null,
  action: String? = null,
  onAction: () -> Unit = {},
) {
  val scheme = MaterialTheme.colorScheme
  val (fill, ink) = tone?.colors() ?: (scheme.primaryContainer to scheme.primary)
  Surface(modifier.fillMaxWidth(), shape = CocoTheme.cardShape, color = fill, contentColor = scheme.onSurface) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = ink)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium)
        points.forEach {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("•", style = MaterialTheme.typography.bodyMedium)
            Text(it, style = MaterialTheme.typography.bodyMedium)
          }
        }
        if (action != null) SecondaryButton(onAction, Modifier.padding(top = 8.dp)) { Text(action) }
      }
    }
  }
}

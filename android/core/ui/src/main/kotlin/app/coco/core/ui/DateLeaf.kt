package app.coco.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A day as a leaf of a wall calendar: the [month] in a strip, the [day] large, the [year] small. The [main] one of a few has the accent. */
@Composable
fun DateLeaf(day: Int, month: String, year: Int, modifier: Modifier = Modifier, main: Boolean = false) {
  val colors = CocoTheme.colors
  Surface(
    modifier.semantics(mergeDescendants = true) {},
    shape = MaterialTheme.shapes.small,
    color = MaterialTheme.colorScheme.background,
    border = BorderStroke(1.dp, colors.divider),
  ) {
    Column(Modifier.width(IntrinsicSize.Max).widthIn(min = 92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        month,
        Modifier.fillMaxWidth().background(if (main) colors.fill else colors.strip).padding(horizontal = 10.dp, vertical = 5.dp),
        color = if (main) colors.onFill else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
      )
      Text(day.toString(), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.headlineMedium)
      Text(year.toString(), Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
  }
}

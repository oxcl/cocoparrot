package app.coco.core.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.colors

/**
 * A small pill that drops from the top of its box while [busy] ("Translating…" with a spinner) and slides back up and
 * out of sight when the translation is done. Put it over the content, under the top bar.
 */
@Composable
fun TranslatingPill(busy: Boolean, modifier: Modifier = Modifier) {
  Box(modifier.clipToBounds(), contentAlignment = Alignment.TopCenter) {
    AnimatedVisibility(
      visible = busy,
      enter = slideInVertically { -it * 2 } + fadeIn(),
      exit = slideOutVertically { -it * 2 } + fadeOut(),
    ) {
      Surface(
        shape = CircleShape,
        color = CocoTheme.colors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, CocoTheme.colors.divider),
        shadowElevation = 3.dp,
        modifier = Modifier.padding(top = 8.dp),
      ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
          Text("Translating…", style = MaterialTheme.typography.labelLarge)
        }
      }
    }
  }
}

package app.coco.assistant.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTheme

/** Something said, as a message in a chat. What wasn't heard of an answer, as it was interrupted, is struck through. */
@Composable
internal fun ColumnScope.LineView(mine: Boolean, said: String, heard: String?, stranger: Boolean) {
  val scheme = MaterialTheme.colorScheme
  val right = mine && !stranger
  Column(Modifier.align(if (mine) Alignment.End else Alignment.Start).padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
    if (stranger) Text("Someone else", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
    Surface(
      Modifier.widthIn(max = 480.dp),
      shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (mine) 18.dp else 6.dp, bottomEnd = if (mine) 6.dp else 18.dp),
      color = if (right) CocoTheme.colors.mine else CocoTheme.colors.quiet,
      contentColor = if (right) CocoTheme.colors.onMine else scheme.onSurface,
    ) {
      Text(
        buildAnnotatedString {
          // The whole text may have come out a little different from its pieces.
          val until = heard?.let { minOf(it.length, said.length) } ?: said.length
          append(said.take(until))
          withStyle(SpanStyle(scheme.onSurfaceVariant, textDecoration = TextDecoration.LineThrough)) { append(said.drop(until)) }
        },
        Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
      )
    }
  }
}

package app.coco.messenger.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.RowMark
import app.coco.core.ui.colors

/**
 * A conversation in a list: the shared Coco row (core:ui CocoListRow) with pinned / starred marks before
 * the name, the draft in red and, when there are several, the phone line as a label.
 */
@Composable
fun ConversationRow(
  title: String,
  snippet: String,
  date: Long,
  unread: Int,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  line: String? = null,
  pinned: Boolean = false,
  starred: Boolean = false,
  draft: Boolean = false,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  CocoListRow(
    title = title,
    time = formatTime(context, date),
    onClick = onClick,
    modifier = modifier,
    unread = unread,
    snippet = if (draft) "Draft: $snippet" else snippet,
    snippetColor = if (draft) MaterialTheme.colorScheme.error else null,
    labels = listOfNotNull(line),
    leading = if (!pinned && !starred) null else {
      {
        if (pinned) RowMark(Icons.Outlined.PushPin, "Pinned")
        if (starred) RowMark(Icons.Filled.Star, "Starred", CocoTheme.colors.star)
      }
    },
    selected = selected,
    onLongClick = onLongClick,
  )
}

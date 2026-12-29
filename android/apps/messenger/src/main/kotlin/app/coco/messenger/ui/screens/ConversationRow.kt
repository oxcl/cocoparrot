package app.coco.messenger.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import app.coco.core.ui.Accent
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Schedule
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
 * the name, the draft in red and, when there are several, the phone line as a label. [status]: whether the last message, if it is
 * one's own, went out; one that didn't is red. The name is in the colour the person gave the chat ([accent]).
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
  status: String? = null,
  selected: Boolean? = null,
  onLongClick: (() -> Unit)? = null,
  accent: Accent? = null,
  muted: Boolean = false,
  tight: Boolean = false,
) {
  val context = LocalContext.current
  val failed = status == "failed"
  val error = MaterialTheme.colorScheme.error
  CocoListRow(
    title = buildAnnotatedString { if (accent == null) append(title) else withStyle(SpanStyle(color = if (CocoTheme.colors.dark) accent.dark else accent.light)) { append(title) } },
    time = formatTime(context, date),
    onClick = onClick,
    modifier = modifier,
    unread = unread,
    snippet = AnnotatedString(if (draft) "Draft: $snippet" else if (failed) "Not sent: $snippet" else snippet),
    snippetMaxLines = if (tight) 1 else 2,
    tight = tight,
    snippetColor = error.takeIf { draft || failed },
    snippetLeading = when (status) {
      "failed" -> ({ RowMark(Icons.Outlined.ErrorOutline, "Not sent", error) })
      "sending" -> ({ RowMark(Icons.Outlined.Schedule, "Sending") })
      "sent" -> ({ RowMark(Icons.Outlined.Check, "Sent") })
      "delivered" -> ({ RowMark(Icons.Outlined.DoneAll, "Delivered") })
      else -> null
    },
    labels = listOfNotNull(line),
    leading = if (!pinned && !starred && !muted) null else {
      {
        if (pinned) RowMark(Icons.Outlined.PushPin, "Pinned")
        if (starred) RowMark(Icons.Filled.Star, "Starred", CocoTheme.colors.star)
        if (muted) RowMark(Icons.Outlined.NotificationsOff, "Muted")
      }
    },
    selected = selected,
    onLongClick = onLongClick,
  )
}

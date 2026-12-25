package app.coco.messenger.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.items.CocoItem
import app.coco.core.ui.BrandTopBar
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ListHeading
import app.coco.core.ui.RowMark
import app.coco.core.ui.colors
import app.coco.messenger.MessengerBrand
import app.coco.messenger.data.Conversation
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.data.contactName

/**
 * A conversation in a list: the shared Coco row (core:ui CocoListRow) with the contact's avatar, pinned / starred marks before
 * the name, the draft in red and, when there are several, the phone line as a label. Used for the cloud lists and the
 * offline list.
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
    snippetMinLines = 2, // every conversation is as tall as a two-line one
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
    start = { CocoAvatar(title) },
  )
}

/** The phone's own SMS, shown before it is connected to the cloud. */
@Composable
fun LocalConversationsScreen(onOpen: (Conversation) -> Unit, onNewMessage: () -> Unit, onSettings: () -> Unit, onOpenHit: (CocoItem) -> Unit) {
  val context = LocalContext.current
  val repo = remember { SmsRepository(context) }
  val conversations by remember { repo.observeConversations() }.collectAsStateWithLifecycle(initialValue = null)
  LocalConversationsContent(conversations, onOpen, onNewMessage, onSettings, onOpenHit)
}

@Composable
fun LocalConversationsContent(
  conversations: List<Conversation>?,
  onOpen: (Conversation) -> Unit,
  onNewMessage: () -> Unit,
  onSettings: () -> Unit,
  onOpenHit: (CocoItem) -> Unit,
) {
  val settings: @Composable RowScope.() -> Unit = { IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") } }
  MessengerHome(rememberHomeTab(), null, onOpenHit) {
    CocoScaffold(
      topBar = { BrandTopBar(actions = settings) },
      floatingActionButton = { CocoFab(Icons.Outlined.Edit, "New message", onNewMessage) },
    ) { padding ->
      if (conversations == null) {
        Box(Modifier.padding(padding)) { CenteredProgress() }
        return@CocoScaffold
      }
      CocoPagedList(
        items = conversations,
        key = { it.threadId },
        modifier = Modifier.padding(padding),
        emptyText = "No messages yet.",
        header = {
          item(key = "cloud") {
            CocoCard(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), onClick = onSettings, color = MaterialTheme.colorScheme.primaryContainer) {
              Text(
                "Not signed in. Tap to sign in: your messages get backed up and you get one inbox across all your phones.",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
              )
            }
          }
          item(key = "heading") { ListHeading("Messages") }
        },
      ) { c ->
        ConversationRow(
          title = contactName(c.address),
          snippet = (if (c.lastIsIncoming) "" else "You: ") + c.snippet,
          date = c.date,
          unread = c.unread,
          onClick = { onOpen(c) },
        )
      }
    }
  }
}

private val previewConversations = listOf(
  Conversation(1, "+1 555 201 3344", "Are you still coming tonight? We're at the place on 5th street", System.currentTimeMillis() - 600_000, 2, true),
  Conversation(2, "Mom", "Call me when you land", System.currentTimeMillis() - 3_600_000, 0, true),
  Conversation(3, "Google", "G-482913 is your Google verification code.", System.currentTimeMillis() - 86_400_000, 14, true),
)

@Preview(name = "Offline list", showSystemUi = true)
@Composable
private fun LocalPreview() {
  CocoTheme(MessengerBrand, darkTheme = false) { LocalConversationsContent(previewConversations, {}, {}, {}, {}) }
}

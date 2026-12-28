package app.coco.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Update
import androidx.compose.ui.graphics.vector.ImageVector
import app.coco.core.model.SidebarView

/** Icons for server-defined views: one vocabulary for every product (messenger sends `icon`, mail is mapped by id). */
object CocoIcons {
  fun forName(name: String?): ImageVector? = when (name?.lowercase()) {
    "inbox" -> Icons.Outlined.Inbox
    "unread" -> Icons.Outlined.MarkEmailUnread
    "star", "starred" -> Icons.Outlined.StarBorder
    "all" -> Icons.Outlined.AllInbox
    "archive" -> Icons.Outlined.Archive
    "sim", "line" -> Icons.Outlined.SimCard
    "scheduled" -> Icons.Outlined.Schedule
    "sent" -> Icons.AutoMirrored.Outlined.Send
    "draft", "drafts" -> Icons.Outlined.Drafts
    "spam" -> Icons.Outlined.Report
    "trash" -> Icons.Outlined.Delete
    "urgent" -> Icons.Outlined.PriorityHigh
    "important" -> Icons.AutoMirrored.Outlined.Label
    "normal" -> Icons.Outlined.Mail
    "updates" -> Icons.Outlined.Update
    "noise" -> Icons.AutoMirrored.Outlined.VolumeOff
    "disposable" -> Icons.Outlined.DeleteSweep
    else -> null
  }

  /** The view's own icon name, else its id, else a label (tiers) or a folder. */
  fun forView(v: SidebarView): ImageVector =
    forName(v.icon) ?: forName(v.id) ?: if (v.tier) Icons.AutoMirrored.Outlined.Label else Icons.Outlined.Folder
}

package app.coco.mail

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import java.time.ZoneId

/** The event in the Coco Calendar app, or its web page when the app isn't on this phone; null when there is neither. */
private fun calendarIntent(context: Context, eventId: String): Intent? {
  val app = Intent(Intent.ACTION_VIEW, Uri.parse("cococalendar://event/${Uri.encode(eventId)}")).setPackage("com.cocoparrot.calendar")
  return if (app.resolveActivity(context.packageManager) != null) app else BuildConfig.CALENDAR_URL.takeIf { it.isNotEmpty() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
}

fun openInCalendar(context: Context, eventId: String) {
  calendarIntent(context, eventId)?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/**
 * For the card above a mail: at most half of the height that is left, and what it doesn't need stays the mail's. (A weight
 * would reserve the half even for a short card.)
 */
fun Modifier.atMostHalfHeight(): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = constraints.maxHeight / 2))
  layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * The invitation of a mail, above its text. The details scroll when there are more than the card's height allows; what can be
 * done stays below them, always in sight. [busy]: a change is on its way. The buttons follow [scopes], this login's permissions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InviteCard(
  invite: Invite,
  scopes: Collection<String>,
  calendar: Calendar,
  busy: Boolean,
  onRespond: (String) -> Unit,
  onImport: () -> Unit,
  onOpen: (eventId: String) -> Unit,
  modifier: Modifier = Modifier,
  zone: ZoneId = ZoneId.systemDefault(),
) {
  val action = invite.action(scopes)
  val context = LocalContext.current
  val openable = invite.events.mapNotNull { it.eventId }.filter { calendarIntent(context, it) != null }
  val single = openable.singleOrNull().takeIf { invite.events.size == 1 }
  val small = MaterialTheme.typography.bodySmall
  CocoCard(modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = CocoTheme.colors.strip) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(invite.heading(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        invite.events.forEachIndexed { i, e ->
          if (i > 0) HorizontalDivider()
          EventDetails(e, calendar, zone)
          e.eventId?.takeIf { single == null && it in openable }?.let { id -> TextButton({ onOpen(id) }) { Text("Open in Calendar") } }
        }
        if (invite.more > 0) Text("and ${invite.more} more", style = small)
        invite.notes.forEach { Text(it, style = small, color = MaterialTheme.colorScheme.onSurfaceVariant) }
      }
      if (action != null || single != null) FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        when (action) {
          InviteAction.Respond -> INVITE_ANSWERS.forEach { (id, label) ->
            val chosen = invite.response == id
            val state = Modifier.semantics { selected = chosen }
            if (chosen) PrimaryButton({ onRespond(id) }, state, enabled = !busy) { Text(label) } else SecondaryButton({ onRespond(id) }, state, enabled = !busy) { Text(label) }
          }
          is InviteAction.Import -> PrimaryButton(onImport, enabled = !busy) { Text(action.label) }
          null -> {}
        }
        if (single != null) TextButton({ onOpen(single) }) { Text("Open in Calendar") }
      }
    }
  }
}

@Composable
private fun EventDetails(e: InviteEvent, calendar: Calendar, zone: ZoneId) {
  val context = LocalContext.current
  val body = MaterialTheme.typography.bodyMedium
  SelectionContainer {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(e.title.ifBlank { "(no title)" }, style = MaterialTheme.typography.titleMedium)
      e.whenLines(calendar, zone, DateFormat.is24HourFormat(context)).forEach { Text(it, style = body) }
      if (e.repeats) Text(e.repeatText ?: "Repeats", style = body)
      if (e.location.isNotBlank()) Text("Place: ${e.location}", style = body)
      e.organizer?.let { Text("Organizer: ${it.text()}", style = body) }
      e.calendar?.let { Text("In your calendar “${it.name}”", style = body) }
    }
  }
  if (e.url.startsWith("https://", ignoreCase = true) || e.url.startsWith("http://", ignoreCase = true)) {
    TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text(e.url) }
  }
  if (e.attendees.isNotEmpty()) Guests(e.attendees)
}

/** How many are invited; a tap shows who, and their answers. */
@Composable
private fun Guests(guests: List<InviteGuest>) {
  var open by rememberSaveable { mutableStateOf(false) }
  val yes = guests.count { it.status == "accepted" }
  Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text((if (guests.size == 1) "1 guest" else "${guests.size} guests") + ", $yes going", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (open) "Hide guests" else "Show guests")
  }
  if (open) SelectionContainer {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { guests.forEach { Text(it.text(), style = MaterialTheme.typography.bodyMedium) } }
  }
}

package app.coco.birthday.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.coco.birthday.data.PersonDto
import app.coco.birthday.BuildConfig
import app.coco.core.handover.CalendarBanner
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.EmptyState
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.StarButton
import app.coco.core.ui.breakable

/**
 * The [dates] a search left (null: not loaded yet), in blocks by how soon they are. Each is a row with the icon of what it
 * is; someone with several dates has several rows, which are selected together. [nobody]: there is no one to search in.
 */
@Composable
fun PeopleTab(
  dates: List<PersonDate>?,
  nobody: Boolean,
  starredOnly: Boolean,
  query: String,
  onQueryChange: (String) -> Unit,
  error: String?,
  refreshing: Boolean,
  onRefresh: () -> Unit,
  selection: ListSelection,
  onOpen: (PersonDto) -> Unit,
  onStar: (PersonDto) -> Unit,
  onAdd: () -> Unit,
  onShowEveryone: () -> Unit,
) = CocoScaffold(
  topBar = { if (selection.active) SelectionTopBar(selection) else CocoTopBar(if (starredOnly) "Starred" else "Upcoming") },
  snackbarHost = { LocalMessages.current.Host() },
  // With nobody to list, the button that fits is in the middle.
  floatingActionButton = { if (!selection.active && !nobody) CocoFab(Icons.Outlined.Add, "Add person", onAdd) },
) { padding ->
  CocoPagedList(
    dates.orEmpty(),
    key = { it.key },
    modifier = Modifier.padding(padding),
    refreshing = refreshing,
    onRefresh = onRefresh,
    group = { soonText(it.event.daysAway) },
    header = {
      if (error != null) item(key = "error") { Box(Modifier.padding(bottom = 8.dp)) { ErrorBanner(error) } }
      item(key = "calendar") { CalendarBanner(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), BuildConfig.CALENDAR_DOWNLOAD) }
      if (!nobody) item(key = "search") {
        SearchInputBar(
          query, onQueryChange, if (starredOnly) "Search starred people" else "Search people",
          leading = { Icon(Icons.Outlined.Search, null, Modifier.padding(horizontal = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
          atBottom = true,
        )
      }
    },
    empty = {
      when {
        dates == null -> if (error == null) EmptyState("Loading…")
        !nobody -> EmptyState("Nobody here matches “$query”.")
        starredOnly -> Nobody("Nobody is starred yet. Star someone to be reminded of them a few days ahead too.", "Show everyone", onShowEveryone)
        else -> Nobody("Nobody here yet. Add someone and their dates, or import them from your contacts in Settings.", "Add person", onAdd)
      }
    },
  ) { (person, event) ->
    CocoListRow(
      title = AnnotatedString(person.name.breakable()),
      time = whenText(event.daysAway),
      onClick = { if (selection.active) selection.toggle(person.id!!) else onOpen(person) },
      onLongClick = { selection.toggle(person.id!!) },
      selected = selection.tick(person.id!!),
      snippet = buildAnnotatedString {
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface)) { append(describe(event)) }
        append("\n" + dateText(event))
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface)) { presentLines(person, event).forEach { append("\n$it") } }
      },
      wrap = true,
      leading = { KindTile(event.kind, Modifier.align(Alignment.Top).padding(end = 10.dp).size(30.dp)) },
      start = { StarButton(person.starred) { onStar(person) } },
    )
  }
}

@Composable
private fun Nobody(text: String, button: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
  EmptyState(text, Modifier.padding(bottom = 0.dp))
  SecondaryButton(onClick) { Text(button) }
}

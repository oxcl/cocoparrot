package app.coco.dialer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.EmptyState
import app.coco.core.ui.ListSelection
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.StarButton
import app.coco.core.ui.Tones
import app.coco.core.ui.breakable
import app.coco.dialer.data.ManyGone
import app.coco.dialer.data.PeopleIndex
import app.coco.dialer.data.Person
import app.coco.dialer.data.dialled
import kotlinx.coroutines.launch

/** "Starred", then everyone by their first letter. */
fun letterOf(person: Person): String = when {
  person.card.starred -> "Starred"
  person.title.first().isLetter() -> app.coco.core.items.TextFold.normalize(person.title).first().uppercase()
  else -> "#"
}

@Composable
fun ContactsTab(
  found: List<Person>?, everyone: PeopleIndex?, query: String, onQuery: (String) -> Unit, selection: ListSelection, onStar: (Person) -> Unit, paths: Paths,
) {
  val data = LocalData.current
  val status by data.status.collectAsStateWithLifecycle()
  val signedIn by data.signedIn.collectAsStateWithLifecycle()
  CocoScaffold(
    topBar = { if (selection.active) SelectionTopBar(selection) else CocoTopBar("Contacts") },
    snackbarHost = { LocalMessages.current.Host() },
    floatingActionButton = { if (!selection.active) CocoFab(Icons.Outlined.Add, "Add contact") { paths.add("") } },
  ) { padding ->
    val number = dialled(query)
    CocoPagedList(
      // Stable: the starred ones keep their order among themselves.
      found.orEmpty().sortedByDescending { it.card.starred }, key = { it.key }, modifier = Modifier.padding(padding),
      refreshing = status.running && status.lastAt > 0,
      onRefresh = if (signedIn) ({ data.scope.launch { data.refresh(); data.syncContacts() } }) else null,
      group = ::letterOf,
      header = {
        item(key = "search") { PeopleSearch(query, onQuery) }
        syncNotice(status.gone, status.error, signedIn, paths.signIn) { choice -> data.scope.launch { data.syncContacts(choice) } }
        if (number != null) item(key = "dial") {
          PrimaryButton({ paths.call(number) }, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), icon = Icons.Outlined.Call) { Text("Call $number") }
        }
      },
      empty = { EmptyState(if (everyone == null) "Loading…" else if (query.isEmpty()) "No contacts yet." else "Nobody here matches “$query”.") },
    ) { person ->
      CocoListRow(
        title = person.title.breakable(), time = "",
        onClick = { if (selection.active) selection.toggle(person.key) else paths.openPerson(person) },
        onLongClick = { selection.toggle(person.key) },
        selected = selection.tick(person.key),
        snippet = person.card.company.takeIf { it.isNotEmpty() && it != person.title },
        wrap = true,
        leading = { CocoAvatar(person.title, Modifier.padding(end = 10.dp)) },
        start = { StarButton(person.card.starred) { onStar(person) } },
      )
    }
  }
}

@Composable
fun PeopleSearch(query: String, onQuery: (String) -> Unit) = SearchInputBar(
  query, onQuery, "Search contacts",
  leading = { Icon(Icons.Outlined.Search, null, Modifier.padding(horizontal = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
  atBottom = true,
)

private fun LazyListScope.syncNotice(gone: Int, error: String?, signedIn: Boolean, onSignIn: () -> Unit, onGone: (ManyGone) -> Unit) {
  val place = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
  if (gone > 0) item(key = "gone") {
    Column(place, verticalArrangement = Arrangement.spacedBy(8.dp)) {
      NoticeCard("$gone contacts are gone from this phone", text = "They are still on the web. Were they deleted on purpose?", tone = Tones.Amber, icon = Icons.Outlined.PersonRemove)
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton({ onGone(ManyGone.Delete) }, Modifier.weight(1f), danger = true) { Text("Delete everywhere") }
        SecondaryButton({ onGone(ManyGone.PutBack) }, Modifier.weight(1f)) { Text("Put them back") }
      }
    }
  }
  else if (error != null) item(key = "error") { NoticeCard("Not synced", place, text = error, tone = Tones.Amber, icon = Icons.Outlined.CloudOff) }
  else if (!signedIn) item(key = "sign-in") {
    NoticeCard("Only on this phone", place, text = "Sign in to have your contacts on the web and your other devices too.", icon = Icons.Outlined.CloudSync, action = "Sign in", onAction = onSignIn)
  }
}

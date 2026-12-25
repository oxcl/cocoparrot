package app.coco.dialer.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.breakable
import app.coco.dialer.data.Person

/** Which contact gets the number. */
@Composable
fun ChooseScreen(onChosen: (Person) -> Unit, onBack: () -> Unit) {
  val people by LocalData.current.people.collectAsStateWithLifecycle()
  var query by rememberSaveable { mutableStateOf("") }
  val found = remember(people, query) { people?.search(query).orEmpty().filter { it.editable } }
  Scaffold(topBar = { CocoTopBar("Add to a contact", onBack) }) { padding ->
    CocoPagedList(
      found, key = { it.key }, modifier = Modifier.padding(padding), header = { item(key = "search") { PeopleSearch(query) { query = it } } },
      emptyText = if (people == null) "Loading…" else if (query.isEmpty()) "No contacts yet." else "Nobody here matches “$query”.",
    ) { person ->
      CocoListRow(
        person.title.breakable(), time = "", onClick = { onChosen(person) }, snippet = person.card.company.takeIf { it.isNotEmpty() && it != person.title }, wrap = true,
        leading = { CocoAvatar(person.title, Modifier.padding(end = 10.dp)) },
      )
    }
  }
}

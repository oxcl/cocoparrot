package app.coco.calendar.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import app.coco.calendar.core.EventSearch
import app.coco.calendar.core.EventText
import app.coco.calendar.core.Occurrence
import app.coco.core.ui.EmptyState
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.rowBlocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Coming events first, then the past ones, newest first. */
@Composable
fun SearchScreen(onBack: () -> Unit, onOpen: (Occurrence) -> Unit) {
  val agenda = rememberAgenda()
  var query by rememberSaveable { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  val found by produceState<List<Occurrence>?>(null, agenda, query) {
    val a = agenda ?: return@produceState
    delay(150)
    value = withContext(Dispatchers.Default) { if (query.isBlank()) null else EventSearch.search(a, query, System.currentTimeMillis()) }
  }
  Scaffold(
    topBar = {
      SearchInputBar(
        query, { query = it }, "Search events",
        leading = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
        focusRequester = focus,
      )
    },
  ) { padding ->
    LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(top = 4.dp)) {
      val all = found ?: return@LazyColumn
      if (all.isEmpty()) item { EmptyState("No events found") }
      val now = System.currentTimeMillis()
      val (past, coming) = all.partition { it.endAt < now }
      rowBlocks(coming + past.asReversed(), key = { "${it.event.id} ${it.start}" }, group = { if (it.endAt < now) "Past" else "Coming" }) { o ->
        EventRow(o, agenda!!.zone, { onOpen(o) }, date = EventText.dates(o.firstDay, o.lastDay, year = true))
      }
    }
  }
}

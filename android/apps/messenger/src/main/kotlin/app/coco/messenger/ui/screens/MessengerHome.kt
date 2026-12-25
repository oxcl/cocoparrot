package app.coco.messenger.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.coco.core.items.CocoItem
import app.coco.core.ui.CocoScaffold

/** The home screen, signed in or not: the [messages], and in their place the search once its button ([SearchButton]) is tapped. */
@Composable
fun MessengerHome(onOpenHit: (CocoItem) -> Unit, messages: @Composable (openSearch: () -> Unit) -> Unit) {
  val search = viewModel<MessageSearchModel>()
  var searching by rememberSaveable { mutableStateOf(false) }
  var typing by remember { mutableStateOf(false) } // the keyboard comes up when search is opened, not on coming back to it
  val places = rememberSaveableStateHolder() // the list is where it was left
  if (!searching) {
    places.SaveableStateProvider("messages") { messages { searching = true; typing = true } }
    return
  }
  // Leaving ends the search: a forgotten line or date would silently narrow the next one.
  val close = { searching = false; search.clear() }
  BackHandler(onBack = close)
  CocoScaffold(topBar = { SearchTopBar(typing, onTyping = { typing = false }, onBack = close) }) { padding -> SearchResults(onOpenHit, Modifier.padding(padding)) }
}

@Composable
fun SearchButton(onClick: () -> Unit) = IconButton(onClick) { Icon(Icons.Outlined.Search, "Search") }

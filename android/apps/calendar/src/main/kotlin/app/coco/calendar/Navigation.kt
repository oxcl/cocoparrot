package app.coco.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.calendar.core.Occurrence
import app.coco.calendar.ui.CalendarOnboarding
import app.coco.calendar.ui.CalendarScreen
import app.coco.calendar.ui.EditorScreen
import app.coco.calendar.ui.EventScreen
import app.coco.calendar.ui.HomeScreen
import app.coco.calendar.ui.ImportScreen
import app.coco.calendar.ui.LocalSignIn
import app.coco.calendar.ui.SearchScreen
import app.coco.calendar.ui.SettingsScreen
import app.coco.calendar.ui.app
import app.coco.calendar.ui.dayOf
import app.coco.calendar.ui.say
import app.coco.core.onboarding.AccountPage
import app.coco.core.onboarding.SetUpPage
import app.coco.core.ui.close
import app.coco.core.ui.closeAll
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey
@Serializable data class EventKey(val id: String, val at: String?) : NavKey

/** A new event on [day] (at [minute]) without an [id]; else that occurrence, edited, or copied into a new event. */
@Serializable data class EditorKey(val id: String? = null, val at: String? = null, val day: Long = 0, val minute: Int? = null, val copy: Boolean = false) : NavKey
@Serializable data object SearchKey : NavKey
@Serializable data class CalendarKey(val id: String) : NavKey
@Serializable data object ImportKey : NavKey
@Serializable data object SettingsKey : NavKey

/** The account and sync. */
@Serializable data object AccountKey : NavKey

/** Setting up the server, for something that needs one. */
@Serializable data object SetUpKey : NavKey

/** [incoming] is what a link, notification or file asks to show; whoever shows it sets it to null. */
@Composable
fun MainNavigation(incoming: MutableStateFlow<Incoming?>) {
  val context = LocalContext.current
  val backStack = rememberNavBackStack(Home)
  var tab by rememberSaveable { mutableIntStateOf(0) }
  // The day the views look at.
  var focus by rememberSaveable { mutableLongStateOf(dayOf(System.currentTimeMillis(), ZoneId.systemDefault().id)) }
  val asked by incoming.collectAsStateWithLifecycle()
  LaunchedEffect(asked) {
    when (val a = asked) {
      is Incoming.OpenEvent -> backStack.add(EventKey(a.id, a.at))
      is Incoming.OpenDate -> {
        backStack.closeAll()
        focus = a.day
      }
      // Stays until the import screen is closed: the file is too big to be part of a key.
      is Incoming.ImportIcs -> {
        if (backStack.lastOrNull() != ImportKey) backStack.add(ImportKey)
        return@LaunchedEffect
      }
      is Incoming.Problem -> context.say(a.message)
      null -> return@LaunchedEffect
    }
    incoming.value = null
  }
  fun close(page: NavKey) {
    if (page == ImportKey) incoming.value = null
    backStack.close(page)
  }
  fun open(o: Occurrence) {
    backStack.add(EventKey(o.eventId, o.start))
  }
  NavDisplay(
    backStack = backStack,
    onBack = { close(backStack.last()) },
    entryProvider = entryProvider {
      entry<Home> {
        CompositionLocalProvider(LocalSignIn provides { backStack.add(AccountKey) }) { HomeScreen(
          tab, { tab = it }, focus, { focus = it }, ::open,
          onNew = { day, minute -> backStack.add(EditorKey(day = day, minute = minute)) },
          onSearch = { backStack.add(SearchKey) },
          onSettings = { backStack.add(SettingsKey) },
        ) }
      }
      entry<EventKey> { key ->
        EventScreen(
          key.id, key.at, { close(key) },
          onEdit = { backStack.add(EditorKey(it.eventId, it.start)) },
          onDuplicate = { backStack.add(EditorKey(it.eventId, it.start, copy = true)) },
        )
      }
      entry<EditorKey> { key ->
        EditorScreen(key.id, key.at, key.day, key.minute, key.copy, onClose = { close(key) }) {
          close(key)
          // What the event screen showed may have moved: it is left too.
          backStack.last().let { if (it is EventKey) close(it) }
        }
      }
      entry<SearchKey> { SearchScreen({ close(SearchKey) }, ::open) }
      entry<SettingsKey> { SettingsScreen({ close(SettingsKey) }, onAccount = { backStack.add(AccountKey) }, onSetUp = { backStack.add(SetUpKey) }) { backStack.add(CalendarKey(it)) } }
      entry<AccountKey> { AccountPage(CalendarOnboarding, onBack = { close(AccountKey) }, onSignOut = app(context)::signOut, what = "events", unsent = app(context).repo::hasUnsent) }
      entry<SetUpKey> { SetUpPage(CalendarOnboarding, onClose = { close(SetUpKey) }) }
      entry<CalendarKey> { key -> CalendarScreen(key.id, { close(key) }) }
      entry<ImportKey> {
        // Kept while the screen animates away, after [incoming] is cleared.
        val file = remember { asked as? Incoming.ImportIcs }
        if (file != null) ImportScreen(file.ics) { close(ImportKey) }
        // The process was restarted: the file is gone.
        else LaunchedEffect(Unit) { close(ImportKey) }
      }
    },
  )
}

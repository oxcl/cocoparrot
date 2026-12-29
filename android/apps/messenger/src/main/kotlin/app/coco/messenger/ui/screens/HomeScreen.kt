package app.coco.messenger.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.translatedSnippet
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.model.SidebarView
import app.coco.core.onboarding.rememberAccess
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.Accents
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.SwipeAction
import app.coco.core.ui.SwipeLeft
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.SwipeTo
import app.coco.messenger.sms.Trash
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoSnackbarHost
import app.coco.core.ui.DrawerEntry
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.ListHeading
import app.coco.core.ui.RefreshWhenOpen
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.ServerDrawer
import app.coco.core.ui.SidebarTopBar
import app.coco.core.ui.rememberListSelection
import app.coco.core.ui.showUndo
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.ConversationItem
import app.coco.messenger.cloud.StateRequest
import app.coco.messenger.cloud.ViewLine
import app.coco.messenger.cloud.hasLines
import app.coco.messenger.data.Contacts
import app.coco.messenger.data.contactName
import app.coco.messenger.ui.AnotherPhone
import app.coco.messenger.ui.ForSims
import app.coco.messenger.ui.SIM_ELSEWHERE
import app.coco.messenger.ui.SIM_HERE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The inbox: a drawer (Inbox/Starred/All/Archive, one entry per phone line, Sent/Drafts/Spam/Trash, Settings) and the
 * selected view's conversations. With an account they come from the server, without one from this phone (PhoneInbox).
 */
@Composable
fun HomeScreen(
  view: String,
  onSelectView: (String) -> Unit,
  onOpen: (ConversationItem, String) -> Unit,
  onCompose: () -> Unit,
  onSettings: () -> Unit,
  onSync: () -> Unit,
  onSetUp: () -> Unit,
  onAddPhone: () -> Unit,
  onScheduled: () -> Unit,
  onOpenHit: (CocoItem) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val drawer = rememberDrawerState(DrawerValue.Closed)
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val ended = (account as? AccountState.SignedOut)?.ended != null
  val views by Cloud.sidebar.sidebar.collectAsStateWithLifecycle()
  val lists by Cloud.lists.collectAsStateWithLifecycle()
  val list = lists[view]
  var refreshing by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var resumed by remember { mutableStateOf(false) }
  val tab = rememberHomeTab()
  val current = views?.view(view)
  // The ticked conversations; the bottom bar then shows the actions (core:ui ListSelection).
  val selection = rememberListSelection(remember(list) { list?.items.orEmpty().map { it.id } }, backEnabled = !drawer.isOpen)
  val multiLine = views?.hasLines == true
  // Kept by this phone, whoever makes the rest of the drawer.
  val scheduled by Cloud.scheduled.collectAsStateWithLifecycle()
  val drawerViews = remember(views, scheduled.size) {
    views?.copy(groups = views!!.groups.map { g -> if (g.views.none { it.id == "sent" }) g else g.copy(views = g.views.flatMap { v -> if (v.id == "sent") listOf(v, SidebarView(SCHEDULED, "Scheduled", "scheduled", count = scheduled.size)) else listOf(v) }) })
  }

  suspend fun refresh() {
    try {
      Cloud.refreshViews(context)
      Cloud.refreshList(context, view)
      error = null
    } catch (e: CancellationException) {
      throw e // the screen left or the view changed mid-refresh: not an error
    } catch (e: Exception) {
      error = e.message ?: "Offline"
      throw e
    }
  }

  LifecycleResumeEffect(Unit) {
    resumed = true
    onPauseOrDispose { resumed = false }
  }
  LaunchedEffect(view, resumed, registered) { if (resumed) Cloud.screens.whileShown { refresh() } }
  // The copy kept on the phone draws at once; the refresh below only updates it.
  LaunchedEffect(view, registered) { if (registered) withContext(Dispatchers.IO) { Cloud.showCachedList(context, view) } }
  LaunchedEffect(view) { selection.clear() }
  Cloud.sidebar.RefreshWhenOpen(drawer.isOpen)
  BackHandler(enabled = !drawer.isOpen && !selection.active && tab.shown == MESSAGES && view != "inbox") { onSelectView("inbox") }

  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(Unit) { Cloud.notices.collect { snackbar.showSnackbar(it, duration = SnackbarDuration.Long) } }

  fun act(label: String, block: suspend () -> Unit) {
    scope.launch {
      runCatching { block() }.onFailure {
        if (it is CancellationException) throw it
        Toast.makeText(context, "$label failed: ${it.message}", Toast.LENGTH_LONG).show()
      }
    }
  }

  val selected = list?.items.orEmpty().filter { it.id in selection }
  val selecting = selection.active
  fun forSelected(label: String, block: suspend (ConversationItem) -> Unit) {
    val targets = selected
    selection.clear()
    act(label) { targets.forEach { block(it) } }
  }
  val selectionActions = if (!selecting) null else buildList<SelectionAction> {
    add(selection.allAction(list?.items.orEmpty().map { it.id }))
    if (view == "trash") {
      add(SelectionAction("Restore", Icons.Outlined.Restore) { forSelected("Restore") { Cloud.setTrashed(context, it.lineId, it.addressKey, false) } })
    } else {
      val anyUnread = selected.any { it.unread > 0 }
      val allStarred = selected.all { it.starred }
      val allPinned = selected.all { it.pinned }
      val allArchived = selected.all { it.archived }
      add(SelectionAction(if (anyUnread) "Read" else "Unread", if (anyUnread) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread) {
        forSelected("Mark") { Cloud.setState(context, it.lineId, it.addressKey, StateRequest(read = anyUnread)) }
      })
      add(SelectionAction(if (allStarred) "Unstar" else "Star", if (allStarred) Icons.Outlined.StarBorder else Icons.Filled.Star) {
        forSelected("Star") { Cloud.setState(context, it.lineId, it.addressKey, StateRequest(starred = !allStarred)) }
      })
      add(SelectionAction(if (allPinned) "Unpin" else "Pin", Icons.Outlined.PushPin) {
        forSelected("Pin") { Cloud.setState(context, it.lineId, it.addressKey, StateRequest(pinned = !allPinned)) }
      })
      add(SelectionAction(if (allArchived) "Inbox" else "Archive", if (allArchived) Icons.Outlined.Inbox else Icons.Outlined.Archive) {
        forSelected("Archive") { Cloud.setState(context, it.lineId, it.addressKey, StateRequest(archived = !allArchived)) }
      })
      add(SelectionAction(if (view == "spam") "Not spam" else "Spam", Icons.Outlined.Report) {
        if (view == "spam") forSelected("Not spam") { Cloud.setSpam(context, it.lineId, it.addressKey, false) }
        else {
          // They are hidden now; the spam is only sent once the snackbar is gone.
          val spam = selected
          selection.clear()
          Cloud.spamWithUndo(context, spam)
          snackbar.showUndo(scope, (spam.singleOrNull()?.let { Contacts.nameOf(context, it.address) } ?: "${spam.size} conversations") + " marked as spam") { Cloud.undoSpam() }
        }
      })
      add(SelectionAction("Delete", Icons.Outlined.Delete) { forSelected("Delete") { Cloud.setTrashed(context, it.lineId, it.addressKey, true) } })
    }
  }

  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  val looks by Cloud.looks.collectAsStateWithLifecycle()
  fun swiped(label: String, c: ConversationItem, undo: StateRequest, block: suspend () -> Unit) {
    act(label, block)
    snackbar.showUndo(scope, "$label: ${Contacts.nameOf(context, c.address)}") { act("Undo") { Cloud.setState(context, c.lineId, c.addressKey, undo) } }
  }
  /** What a swipe to the left does with [c] in this view. */
  fun swipeOf(c: ConversationItem): SwipeAction? = if (selecting || view == "trash" || view == "drafts") null else when (prefs.swipe) {
    SwipeTo.Nothing -> null
    SwipeTo.Archive -> if (view == "spam") null else SwipeAction(if (c.archived) "Move to inbox" else "Archive", if (c.archived) Icons.Outlined.Inbox else Icons.Outlined.Archive, leaves = view == "inbox" || view == "archive") {
      swiped(if (c.archived) "Moved to inbox" else "Archived", c, StateRequest(archived = c.archived)) { Cloud.setState(context, c.lineId, c.addressKey, StateRequest(archived = !c.archived)) }
    }
    SwipeTo.Delete -> SwipeAction("Delete", Icons.Outlined.Delete, danger = true) {
      act("Delete") { Cloud.setTrashed(context, c.lineId, c.addressKey, true) }
      snackbar.showUndo(scope, "Deleted: ${Contacts.nameOf(context, c.address)}") { act("Undo") { Cloud.setTrashed(context, c.lineId, c.addressKey, false) } }
    }
    SwipeTo.Read -> SwipeAction(if (c.unread > 0) "Mark read" else "Mark unread", if (c.unread > 0) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread, leaves = view == "unread") {
      act("Mark") { Cloud.setState(context, c.lineId, c.addressKey, StateRequest(read = c.unread > 0)) }
    }
  }

  fun whereOf(line: ViewLine) = (if (Cloud.isOwn(context, line.id)) "This phone" else line.deviceName) + if (line.online) "" else " · offline"
  // Without an account Android has to say which SIM cards there are; a server has at least one line for each phone.
  var simsKnown by remember(registered) { mutableStateOf(registered || ForSims.granted(context)) }
  val showSims = rememberAccess(ForSims) {
    simsKnown = true
    act("Refresh") { Cloud.refreshViews(context) }
  }
  val addSim = rememberFeature(AnotherPhone, onSetUp, onReady = onAddPhone)

  val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
  // Composed when the drawer opens, so that it comes before every other one.
  if (drawer.isOpen) BackHandler { scope.launch { drawer.close() } }
  ModalNavigationDrawer(
    drawerState = drawer,
    gesturesEnabled = drawer.isOpen, // a swipe goes to the other tab
    drawerContent = {
      ServerDrawer(
        subtitle = CocoAuth.account.user?.username,
        sidebar = drawerViews,
        selectedId = view,
        onSelect = { v ->
          if (v.id == SCHEDULED) {
            scope.launch { drawer.close() }
            return@ServerDrawer onScheduled()
          }
          tab.show(MESSAGES) // a view picked from the drawer is shown
          onSelectView(v.id)
          scope.launch { drawer.close() }
        },
        onSettings = {
          scope.launch { drawer.close() }
          onSettings()
        },
        dot = { it.line != null },
        viewSubtitle = { v -> v.line?.let { whereOf(it) } },
        mark = { v -> v.line?.let { if (Cloud.isOwn(context, it.id)) SIM_HERE else SIM_ELSEWHERE } },
        // Offline lines are greyed out (their history is still readable).
        dimmed = { v -> v.line?.online == false || !v.enabled },
        emptyGroupText = { g -> "No SIM card".takeIf { g.id == "lines" && simsKnown } },
        groupEnd = { g ->
          if (g.id == "lines") {
            if (!simsKnown) DrawerEntry("Show this phone's SIM cards", Icons.Outlined.SimCard, selected = false, onClick = showSims)
            DrawerEntry("Add a SIM card", Icons.Outlined.Add, selected = false, onClick = { scope.launch { drawer.close() }; addSim() })
          }
        },
      )
    },
  ) {
    MessengerHome(tab, selectionActions, onOpenHit, onSetUp) {
      CocoScaffold(
        topBar = { if (selecting) SelectionTopBar(selection) else SidebarTopBar(openDrawer) },
        snackbarHost = { CocoSnackbarHost(snackbar) },
        floatingActionButton = { if (!selecting) CocoFab(Icons.Outlined.Edit, "Compose", onCompose) },
      ) { padding ->
        if (list == null) {
          Box(Modifier.padding(padding)) {
            if (error != null) Text("Can't reach the cloud: $error", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.error)
            else CenteredProgress()
          }
          return@CocoScaffold
        }
        CocoPagedList(
          items = list.items,
          key = { it.id + (it.draftId ?: "") },
          modifier = Modifier.padding(padding),
          refreshing = refreshing,
          onRefresh = {
            scope.launch {
              refreshing = true
              runCatching { refresh() } // the banner says why it failed
              refreshing = false
            }
          },
          hasMore = list.hasMore,
          onLoadMore = { scope.launch { runCatching { Cloud.loadMore(context, view) } } },
          emptyText = "Nothing here.",
          header = {
            item(key = "heading") {
              ListHeading(current?.name ?: "Inbox", current?.unread ?: 0, current?.line?.let { whereOf(it) })
            }
            if (view == "trash") item(key = "trash") {
              Text("Messages in the trash are deleted for good after ${Trash.DAYS} days.", Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (ended) item(key = "ended") {
              Text(
                buildAnnotatedString {
                  append("Coco Cloud is off: you were signed out. ")
                  withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) { append("Turn it on again") }
                },
                Modifier.fillMaxWidth().clickable(onClick = onSync).padding(horizontal = 24.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            if (error != null) item(key = "offline") { ErrorBanner("Offline: showing what was last loaded") }
          },
        ) { c ->
          val toggle = { selection.toggle(c.id) }
          val look = looks[c.addressKey]
          SwipeLeft(swipeOf(c)) { ConversationRow(
            title = contactName(c.address),
            snippet = when {
              view == "drafts" -> c.snippet
              c.draft != null -> c.draft
              c.fromMe -> (if (c.status == "failed") "" else "You: ") + (Cloud.sentTranslations.typedFor(c.snippet) ?: c.snippet)
              !registered -> c.snippet
              else -> translatedSnippet(c.snippet, "sms:${c.addressKey}", Cloud.translations, Cloud.translation) { Cloud.api(context).translate }
            },
            date = c.lastDate,
            unread = c.unread,
            onClick = { if (selecting) toggle() else onOpen(c, view) },
            line = c.line.takeIf { multiLine && !view.startsWith("line:") && it.isNotEmpty() },
            pinned = c.pinned,
            starred = c.starred,
            draft = c.draft != null,
            status = c.status.takeIf { c.draft == null },
            selected = selection.tick(c.id),
            onLongClick = if (view == "drafts") null else toggle,
            accent = Accents.choices[look?.color],
            muted = look?.isMuted() == true,
            tight = prefs.tightList,
          ) }
        }
      }
    }
  }
}

/** The entry of the drawer that opens [ScheduledScreen]. */
private const val SCHEDULED = "scheduled"

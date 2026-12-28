package app.coco.mail

import androidx.compose.ui.platform.LocalContext
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Settings
import app.coco.core.common.copyToClipboard
import app.coco.core.ui.AllDone
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoSnackbarHost
import app.coco.core.ui.rowGroups
import app.coco.core.ui.TabAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.common.CocoTime
import app.coco.core.ui.SecondaryButton
import app.coco.core.common.OneTimeCode
import app.coco.core.items.CocoItem
import app.coco.core.items.CocoQuery
import app.coco.core.items.FilterContainer
import app.coco.core.items.TextFold
import app.coco.core.search.AgentHit
import app.coco.core.search.AgentState
import app.coco.core.search.SearchState
import app.coco.core.search.Tier
import app.coco.core.ui.AgentResults
import app.coco.core.ui.AiSearchRow
import app.coco.core.ui.BottomTab
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.RowMark
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.EmptyState
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.ListHeading
import app.coco.core.ui.ListSelection
import app.coco.core.ui.LoadingFooter
import app.coco.core.ui.NothingFound
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.RefreshWhenOpen
import app.coco.core.ui.SearchFilterBar
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.SelectionAction
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.SidebarTopBar
import app.coco.core.ui.TabbedHome
import app.coco.core.ui.agentPreview
import app.coco.core.ui.highlighted
import app.coco.core.ui.rememberListSelection
import app.coco.core.ui.snippetAround
import kotlinx.coroutines.launch
/** "Name <a@b.c>" -> "Name"; plain addresses stay as they are. */
fun senderName(from: String?): String {
    val f = from?.trim().orEmpty()
    if (f.isEmpty()) return "(unknown)"
    val i = f.indexOf('<')
    return (if (i > 0) f.substring(0, i).trim().trim('"') else f.trim('<', '>')).ifEmpty { f }
}

/** The address a mail came to: the account's, or for a whole [domain] the one of its addresses the mail was sent to. */
fun mailboxOf(m: MailItem, domain: Boolean): String {
    if (!domain) return m.account_email
    return m.to_addr.orEmpty().split(',').map { emailOf(it) }.firstOrNull { it.endsWith("@" + m.account_email.lowercase()) } ?: m.account_email
}

/** The block of the list a mail belongs to, by the days since it came. */
fun dayGroup(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String = when (daysAgo(ms, now, zone)) {
    in Long.MIN_VALUE..0 -> "Today"
    1L -> "Yesterday"
    in 2..7 -> "Last week"
    else -> "Older"
}

private fun daysAgo(ms: Long, now: Long, zone: ZoneId): Long {
    fun day(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()
    return day(now) - day(ms)
}

/** What a row says under its block's name: the time today and yesterday, the weekday last week, then the (Gregorian) date. */
fun rowTime(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), use24Hour: Boolean = true): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    return when (daysAgo(ms, now, zone)) {
        in Long.MIN_VALUE..1 -> DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale).format(at)
        in 2..7 -> DateTimeFormatter.ofPattern("EEE", locale).format(at)
        else -> CocoTime.short(ms, now, zone, locale)
    }
}

/** What an empty list of this view says. */
fun emptyText(view: View, offline: Boolean): String =
    if (offline) "Nothing from ${view.title} is saved on this phone." else "No mail in ${view.title}."

/** The tabs, two left and two right of the button that writes a mail; everything else is in the sidebar. */
private fun tabs(live: Boolean) = listOf(
    BottomTab("Inbox", Icons.Outlined.Inbox, dot = !live),
    BottomTab("All mail", Icons.Outlined.MailOutline),
    BottomTab("Search", Icons.Outlined.Search),
    BottomTab("Settings", Icons.Outlined.Settings),
)

/** The home screen: the inbox (or what the sidebar opened), all mail, search and settings, one tab each. */
@Composable
fun ListScreen(vm: AppViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val search by vm.searchState.collectAsStateWithLifecycle()
    val agent by vm.agent.state.collectAsStateWithLifecycle()
    var typing by remember { mutableStateOf(false) }
    Mail.sidebar.RefreshWhenOpen(drawer.isOpen)

    val found = remember(search.results) { search.results.map { it.toMailItem() } }
    val chosen = remember(agent) { agent.hits.map { it.item.toMailItem() } } // by the AI
    val shown: List<MailItem> = when (vm.tab) {
        SEARCH -> if (agent != AgentState.Idle) chosen else found
        SETTINGS -> emptyList()
        else -> vm.list.items.toList()
    }
    val selection = rememberListSelection(shown.map { it.key() })
    val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
    BackHandler(enabled = vm.tab == INBOX && vm.mailbox.view.key != DEFAULT_VIEW.key && !selection.active) { vm.selectView(DEFAULT_VIEW) }
    // Composed when the drawer opens, so that it comes before every other one.
    if (drawer.isOpen) BackHandler { scope.launch { drawer.close() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen, // a swipe goes to the next tab
        drawerContent = { SideMenu(vm) { scope.launch { drawer.close() } } },
    ) {
        TabbedHome(
            tabs(vm.live), vm.tab, vm::showTab,
            selectionActions = if (selection.active) selectionActions(vm, selection, shown) else null,
            action = TabAction("Compose", Icons.Outlined.Edit) {
                if (vm.accountsLoaded && vm.accounts.isEmpty()) vm.push(Route.AddAccount) // there is nothing to send from yet
                else vm.write(Draft(id = newDraftId()))
            },
            onTap = { tab ->
                if (tab == INBOX) vm.selectView(DEFAULT_VIEW) // also back from what the sidebar opened
                typing = tab == SEARCH
            },
        ) { tab ->
            when (tab) {
                SEARCH -> SearchTab(vm, selection, search, found, agent, typing) { typing = false }
                SETTINGS -> SettingsScreen(vm)
                else -> MailTab(vm, if (tab == ALL_MAIL) vm.allMail else vm.mailbox, selection, openDrawer)
            }
        }
    }
}

/** A list tab: the bar with the button that opens the sidebar, and the mail of [list]. */
@Composable
private fun MailTab(vm: AppViewModel, list: MailList, selection: ListSelection, onSidebar: () -> Unit) = CocoScaffold(
    topBar = { if (selection.active) SelectionTopBar(selection) else SidebarTopBar(onSidebar) },
    snackbarHost = { CocoSnackbarHost(vm.messages) },
) { pad ->
    Column(Modifier.padding(pad)) {
        vm.accounts.filter { it.status != "ok" }.takeIf { it.isNotEmpty() }?.let { bad ->
            ErrorBanner("Needs reconnect: " + bad.joinToString { it.email })
        }
        vm.error?.let { e -> ErrorBanner(e) { vm.error = null } }
        if (list.offline) OfflineHint("Offline: showing mail saved on this phone")
        val view = list.view
        val written by vm.box.drafts.collectAsStateWithLifecycle()
        val drafts = if (view.key != "DRAFT") emptyList() else written.filter { view.account == null || it.account == view.account }
        // Another view starts at its top.
        key(view) {
            CocoPagedList(
                items = list.items,
                key = { it.key() },
                refreshing = list.refreshing && !list.loadingMore,
                onRefresh = { vm.syncAll() },
                hasMore = list.hasMore,
                loadingMore = list.loadingMore,
                onLoadMore = { vm.loadMore(list) },
                group = { dayGroup(it.internal_date) },
                contentPadding = PaddingValues(top = 4.dp, bottom = 4.dp),
                empty = {
                    when {
                        drafts.isNotEmpty() -> Unit
                        vm.accountsLoaded && vm.accounts.isEmpty() -> NoAccounts(vm)
                        vm.accountsLoaded && !list.offline && view.key == "inbox" -> AllDone("Your inbox is empty.")
                        else -> EmptyState(emptyText(view, list.offline))
                    }
                },
                header = {
                    item(key = "heading") { ListHeading(view.title, if (view.key == "DRAFT") 0 else vm.sidebar.view(view.key)?.unread ?: 0) }
                    // What is being written in Coco comes before the drafts a provider keeps.
                    rowGroups(drafts, key = { "draft:${it.id}" }) { DraftRow(it) { vm.resume(it) } }
                },
            ) { OpenableRow(vm, it, selection) }
        }
    }
}

/**
 * The search tab: the field and the chips at the top, and what was found. Typing searches this phone and the server's
 * index (all accounts); the keyboard's search key also asks each provider. With [typing] the field takes the keyboard.
 */
@Composable
private fun SearchTab(vm: AppViewModel, selection: ListSelection, search: SearchState<CocoItem>, found: List<MailItem>, agent: AgentState, typing: Boolean, onTyping: () -> Unit) = CocoScaffold(
    topBar = { if (selection.active) SelectionTopBar(selection) else SearchTopBar(vm, typing, onTyping) },
    snackbarHost = { CocoSnackbarHost(vm.messages) },
) { pad ->
    val aiAvailable by vm.agent.available.collectAsStateWithLifecycle()
    // Back from an AI search goes to the normal results first.
    BackHandler(enabled = !selection.active && agent != AgentState.Idle) { vm.agent.reset() }
    Column(Modifier.padding(pad)) {
        vm.error?.let { e -> ErrorBanner(e) { vm.error = null } }
        if (!vm.isSearch) EmptyState("Search all your mail: words, names, addresses.")
        else if (agent != AgentState.Idle) {
            AgentResults(agent, onStop = vm.agent::stop, onClose = vm.agent::reset, onRetry = vm.agent::retry) { hit -> OpenableRow(vm, remember(hit) { hit.item.toMailItem() }, selection, ai = hit) }
        } else {
            // The shared tier ladder (core:search): mail on this phone, the server's index while typing,
            // the providers on the search key. Results only append; matches are highlighted.
            val query = remember(search.query) { vm.search.parse(search.query) }
            val focus = LocalFocusManager.current
            // "Search with AI" once the normal search has finished; it needs words to go by.
            val askAi = if (search.settled && aiAvailable && vm.query.isNotBlank()) {
                { focus.clearFocus(); vm.searchWithAi() }
            } else null
            CocoPagedList(
                items = found,
                key = { it.key() },
                hasMore = !search.done,
                loadingMore = false,
                onLoadMore = { vm.loadMoreSearch() },
                header = { if (askAi != null && found.isNotEmpty()) item(key = "ai") { AiSearchRow(askAi) } },
                footer = {
                    item(key = "search-footer") {
                        val error = search.error
                        when {
                            search.running == Tier.Upstream.wire -> LoadingFooter("Searching your mailboxes…")
                            search.running != null -> LoadingFooter()
                            else -> Column {
                                error?.let { ErrorBanner(it) }
                                if (search.settled && found.isEmpty()) NothingFound(askAi, hint = "The search key on the keyboard also asks your mail providers.".takeIf { !search.done })
                            }
                        }
                    }
                },
            ) { OpenableRow(vm, it, selection, query) }
        }
    }
}

/** A [MailRow] that opens its mail, or ticks it while mail is being selected. */
@Composable
private fun OpenableRow(vm: AppViewModel, m: MailItem, selection: ListSelection, query: CocoQuery? = null, ai: AgentHit? = null) {
    val context = LocalContext.current
    MailRow(
        m, domain = vm.accounts.any { it.id == m.account_id && it.provider == "domain" }, query = query, ai = ai, selected = selection.tick(m.key()),
        onPress = { vm.prefetch(m) },
        onLongClick = { selection.toggle(m.key()) },
        onCopyCode = { code ->
            if (selection.active) selection.toggle(m.key())
            else { copyToClipboard(context, code); vm.markAllSeen(listOf(m), true) }
        },
    ) { if (selection.active) selection.toggle(m.key()) else vm.open(m) }
}

/** Something being written, or on its way. A tap goes on with it. */
@Composable
private fun DraftRow(d: Draft, onOpen: () -> Unit) {
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val to = listOf(d.to, d.cc, d.bcc).flatMap(::splitAddresses)
    CocoListRow(
        title = "To: " + to.joinToString { senderName(it) }.ifEmpty { "(no one yet)" },
        time = rowTime(d.updatedAt, use24Hour = use24Hour),
        onClick = onOpen,
        subtitle = d.subject.ifBlank { d.firstWords.ifBlank { "(empty)" } },
        snippet = d.error?.let { "Not sent: $it" },
        snippetColor = MaterialTheme.colorScheme.error,
        snippetMaxLines = Int.MAX_VALUE,
        labels = listOfNotNull(draftState(d.state)),
        compact = true,
    )
}

/** How far a mail on its way has got; null for one still being written. */
fun draftState(state: String): String? = when (state) {
    "queued", "sending" -> "Sending…"
    "waiting" -> "Waiting for a connection"
    else -> null
}

/** A sign-in without any mail account yet. */
@Composable
private fun NoAccounts(vm: AppViewModel) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        EmptyState("No mail accounts yet.")
        if (vm.canConnect) Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
            PrimaryButton({ vm.push(Route.AddAccount) }, Modifier.fillMaxWidth()) { Text("Add account") }
        }
    }
}

/** The bar of selection mode: what can be done with the ticked mail in this view. */
@Composable
private fun selectionActions(vm: AppViewModel, selection: ListSelection, shown: List<MailItem>): List<SelectionAction> {
    val chosen = shown.filter { it.key() in selection }
    val anyUnread = chosen.any { it.unread == 1 }
    fun done(act: () -> Unit) = { act(); selection.clear() }
    fun move(to: Move) = done { vm.moveAll(chosen, to) }
    val label = if (vm.tab == SEARCH) null else vm.list.view.key
    return buildList {
        val all = selection.allAction(shown.map { it.key() }).copy(rare = true)
        val seen =
            if (anyUnread) SelectionAction("Mark as read", Icons.Outlined.MarkEmailRead, onClick = done { vm.markAllSeen(chosen, true) })
            else SelectionAction("Mark as unread", Icons.Outlined.MarkEmailUnread, onClick = done { vm.markAllSeen(chosen, false) })
        when (label) {
            "TRASH" -> {
                add(SelectionAction("Restore", Icons.Outlined.Inbox, onClick = move(Move.Restore)))
                add(seen)
            }
            "SPAM" -> {
                add(SelectionAction("Not spam", Icons.Outlined.Inbox, onClick = move(Move.NotSpam)))
                add(seen)
                add(SelectionAction("Delete", Icons.Outlined.Delete, danger = true, onClick = move(Move.Delete)))
            }
            else -> {
                add(SelectionAction("Archive", Icons.Outlined.Archive, onClick = move(Move.Archive)))
                add(seen)
                add(SelectionAction("Delete", Icons.Outlined.Delete, danger = true, onClick = move(Move.Delete)))
                if (label == "STARRED") add(SelectionAction("Unstar", Icons.Outlined.StarBorder, rare = true, onClick = move(Move.Unstar)))
                else add(SelectionAction("Star", Icons.Outlined.StarBorder, rare = true, onClick = move(Move.Star)))
                add(SelectionAction("Spam", Icons.Outlined.Report, rare = true, onClick = move(Move.Spam)))
            }
        }
        add(all)
    }
}

/** The search field in the title's place and the filter chips under it. */
@Composable
private fun SearchTopBar(vm: AppViewModel, typing: Boolean, onTyping: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(typing) {
        if (typing) {
            requester.requestFocus()
            keyboard?.show()
            onTyping()
        }
    }
    Column {
        SearchInputBar(
            query = vm.query,
            onQueryChange = { vm.onQueryChange(it) },
            placeholder = "Search mail",
            leading = { Icon(Icons.Outlined.Search, null, Modifier.padding(horizontal = 12.dp)) },
            onSubmit = { vm.submitSearch(); focus.clearFocus() },
            focusRequester = requester,
        )
        SearchFilterBar(
            filters = vm.filters,
            onChange = vm::setSearchFilters,
            contacts = vm::searchContacts,
            modifier = Modifier.padding(bottom = 4.dp),
            containers = vm.accounts.map { FilterContainer(it.id.toString(), it.email) },
            containerLabel = "Account",
        )
    }
}

/**
 * One mail as the shared Coco row (core:ui CocoListRow): sender, subject and the mailbox it came to on a line each, the
 * time and the tier's label at the end. A search result also shows where the [query]'s words are, highlighted with the
 * shared folding (core:items); one the [ai] chose shows the preview and the marks it gave. A mail with a one-time code has
 * a button under it that copies the code ([onCopyCode]).
 */
@Composable
fun MailRow(
    m: MailItem,
    domain: Boolean,
    query: CocoQuery? = null,
    ai: AgentHit? = null,
    selected: Boolean? = null,
    onPress: () -> Unit,
    onLongClick: () -> Unit,
    onCopyCode: (String) -> Unit,
    onClick: () -> Unit,
) {
    val sender = remember(m.from_addr) { senderName(m.from_addr) }
    val found = query != null || ai != null
    val context = LocalContext.current
    val use24Hour = DateFormat.is24HourFormat(context)
    val whenText = remember(m.internal_date, found, use24Hour) { if (found) CocoTime.short(context, m.internal_date) else rowTime(m.internal_date, use24Hour = use24Hour) }
    val snippet = remember(m.snippet) { readableSnippet(m.snippet) }
    val code = remember(m.subject, snippet) { OneTimeCode.find("${m.subject.orEmpty()}\n$snippet") }
    val subject = m.subject?.ifBlank { null } ?: "(no subject)"
    val accent = MaterialTheme.colorScheme.primary
    val mark = MaterialTheme.colorScheme.primaryContainer
    val words = query?.words.orEmpty()
    fun lit(text: String) = highlighted(text, TextFold.highlights(text, words), accent, mark)
    CocoListRow(
        title = remember(sender, words) { lit(sender) },
        time = whenText,
        onClick = onClick,
        unread = if (m.unread == 1) 1 else 0,
        subtitle = remember(subject, words) { lit(subject) },
        snippet = if (!found) null else remember(snippet, words, ai) {
            ai?.let { agentPreview(it, accent, mark) }
                ?: snippetAround(snippet, TextFold.highlights(snippet, words)).let { (t, r) -> highlighted(t, r, accent, mark) }
        },
        snippetMaxLines = if (ai != null) 4 else 2,
        snippetLeading = if (ai?.written != true) null else ({ RowMark(Icons.Outlined.AutoAwesome, "Written by AI", MaterialTheme.colorScheme.primary) }),
        footer = remember(m, domain) { mailboxOf(m, domain) },
        labels = listOfNotNull(m.tier?.replaceFirstChar { it.uppercase() }),
        compact = true,
        onPress = onPress,
        onLongClick = onLongClick,
        selected = selected,
        below = code?.let { { SecondaryButton({ onCopyCode(it) }, icon = Icons.Outlined.ContentCopy, compact = true) { Text("Copy $it") } } },
    )
}

/** A quiet line above a list or message shown from the copy kept on the phone. */
@Composable
fun OfflineHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

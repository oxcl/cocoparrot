package app.coco.mail

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.coco.core.ai.DocumentTranslation
import app.coco.core.common.CocoTime
import app.coco.core.cloud.CloudSync
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.items.FilterContact
import app.coco.core.items.SearchFilters
import app.coco.core.search.AgenticSearch
import app.coco.core.search.CocoSearch
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.coco.core.search.SearchState
import app.coco.core.search.SearchTiers
import app.coco.core.store.CocoStore
import app.coco.core.ui.showMessage
import app.coco.core.model.SidebarResponse
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * Navigation 3 destinations. The back stack lives in [AppViewModel]: it survives rotation, and process death through
 * the saved state (see [encodeBackStack]).
 */
@Serializable
sealed interface Route : NavKey {
  @Serializable data object Inbox : Route
  /** Who is signed in, password, devices, sign out: from Settings. */
  @Serializable data object CocoAccount : Route
  /** Just the translation settings, from the translate bar's menu. */
  @Serializable data object TranslationSettings : Route
  @Serializable data class Detail(val item: MailItem) : Route
  @Serializable data class Compose(val draft: Draft) : Route
  @Serializable data object AddAccount : Route
  @Serializable data object AddDomain : Route
  @Serializable data class Aliases(val account: Account) : Route
  @Serializable data class Proton(val email: String = "") : Route
  @Serializable data class Imap(val email: String = "") : Route
}

/**
 * Who answers or forwards mail of [account]: the account itself, and on an own domain also the address there that the
 * mail came to (or was sent from). Never quietly another account, which would show the reader an address that was kept
 * from them: when it can't be told, the draft has no sender and one has to be chosen.
 */
fun Draft.sentBy(accounts: List<Account>, account: Int, item: MailItem, m: FullMessage): Draft {
  val domain = accounts.firstOrNull { it.id == account && it.provider == "domain" }?.email ?: return copy(account = account)
  val address = sentAs(domain, item, m) ?: return copy(account = null)
  return copy(account = account, from = address)
}

/** The address @[domain] that a mail came to or was sent from. */
fun sentAs(domain: String, item: MailItem, m: FullMessage): String? =
  listOf(m.alias?.address, item.to_addr, m.to, item.from_addr, m.from).flatMap { emailsOf(it).split(", ") }.firstOrNull { it.endsWith("@$domain") }

/** Same message across lists and passes. */
fun MailItem.key() = "$account_id/$id"

private val backStackSerializer = ListSerializer(Route.serializer())
/** The tabs of the home screen, in their order. */
const val INBOX = 0
const val ALL_MAIL = 1
const val SEARCH = 2
const val SETTINGS = 3

private const val SAVED_STACK = "backStack"

/** The back stack as saved-state text. */
fun encodeBackStack(stack: List<Route>): String = CocoJson.encodeToString(backStackSerializer, stack)

/** A saved back stack, or just the inbox when there is none (or it can't be read). The inbox is always at the bottom. */
fun decodeBackStack(saved: String?): List<Route> {
  val stack = saved?.let { runCatching { CocoJson.decodeFromString(backStackSerializer, it) }.getOrNull() }.orEmpty()
  return if (stack.firstOrNull() == Route.Inbox) stack else listOf(Route.Inbox)
}

private const val NO_CONNECTION = "No connection"

/** One mail on the reading screen: the one that was opened, or another of its conversation, unfolded there. */
class OpenMail(item: MailItem) {
  var item by mutableStateOf(item)
  val key = item.key()
  var message by mutableStateOf<FullMessage?>(null)
  var loading by mutableStateOf(false)
  /** [message] is the copy kept on the phone: the server couldn't be reached. */
  var offline by mutableStateOf(false)
  /** Why there is nothing to read. */
  var failed by mutableStateOf<String?>(null)
  /** Another mail of the conversation shows only its first line until it is unfolded. */
  var unfolded by mutableStateOf(false)
  /** Its translation, once the mail is here and says who sent it. Kept here, so it is still there after a rotation or a reply. */
  var translation by mutableStateOf<DocumentTranslation?>(null)
  var job: Job? = null
}

/** The mail that was opened, and the others of its conversation. Every mail has its own row in the lists; this is where they meet. */
class Conversation(val opened: OpenMail) {
  var before by mutableStateOf<List<OpenMail>>(emptyList())
  var after by mutableStateOf<List<OpenMail>>(emptyList())
  val all get() = before + opened + after
  var job: Job? = null

  /** [items], the whole conversation, oldest first; a mail that is here already stays as it is. */
  fun place(items: List<MailItem>) {
    val at = items.indexOfFirst { it.key() == opened.key }.takeIf { it >= 0 } ?: return
    val here = all.associateBy { it.key }
    fun mail(item: MailItem) = here[item.key()]?.also { it.item = item } ?: OpenMail(item)
    val (first, last) = items.take(at).map(::mail) to items.drop(at + 1).map(::mail)
    if (first != before) before = first
    if (last != after) after = last
  }
}

/** One mailbox on the screen: a view and the mail loaded of it, newest first. */
class MailList(val view: View) {
  val items = mutableStateListOf<MailItem>()
  var hasMore by mutableStateOf(false)
  var refreshing by mutableStateOf(false)
  /** True while an older page is being fetched (scrolling down), for the footer spinner. */
  var loadingMore by mutableStateOf(false)
  /** The server couldn't be reached: the list shows the copy kept on the phone. */
  var offline by mutableStateOf(false)
  /** [items] holds what the server or the phone's copy had; until then the copy is looked for first. */
  var loaded by mutableStateOf(false)
  /** The first page came from the server, so a refresh may join what is shown to the new one. */
  var fetched = false
  /** Where the next page of a provider's own folder starts. */
  var cursor: String? = null
  var job: Job? = null
}

/**
 * What a list shows once its first page has been asked for again: the page is the truth down to its last mail, so what it
 * no longer has is gone, except the mail being read ([open], its key); the older mail loaded by scrolling stays.
 */
fun joinPage(shown: List<MailItem>, page: InboxPage, open: String?): List<MailItem> {
  val fresh = page.items.map { it.key() }.toSet()
  val end = if (page.hasMore) page.items.lastOrNull()?.internal_date ?: Long.MIN_VALUE else Long.MIN_VALUE
  return (page.items + shown.filter { it.key() !in fresh && (it.internal_date < end || it.key() == open) }).sortedByDescending { it.internal_date }
}

class AppViewModel(app: Application, saved: SavedStateHandle) : AndroidViewModel(app) {
  val account = CocoAuth.account
  val api = Mail.api
  private val cache = Mail.cache
  private val store = CocoStore.get(app)
  val settings = Mail.settings
  /** Everything being written. */
  val box = Mail.drafts

  var signedIn by mutableStateOf(account.isSignedIn); private set
  var error by mutableStateOf<String?>(null)

  // navigation: the top of the stack is what's shown; written to the saved state only when Android asks for it
  val backStack = mutableStateListOf<Route>().apply {
    addAll(if (signedIn) decodeBackStack(saved.get<Bundle>(SAVED_STACK)?.getString(SAVED_STACK)) else listOf(Route.Inbox))
  }
  init {
    saved.setSavedStateProvider(SAVED_STACK) { Bundle().apply { putString(SAVED_STACK, encodeBackStack(backStack.toList())) } }
  }
  fun push(s: Route) { backStack.add(s) }
  fun back() { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
  private fun resetStack() { backStack.clear(); backStack.add(Route.Inbox); showTab(INBOX) }

  /** The tab shown: [INBOX], [ALL_MAIL], [SEARCH] or [SETTINGS]. */
  var tab by mutableStateOf(INBOX); private set
  /** The first tab: the inbox, or what was picked in the sidebar until the Inbox tab is tapped again. */
  var mailbox by mutableStateOf(MailList(DEFAULT_VIEW)); private set
  val allMail = MailList(ALL_VIEW)
  /** The list the open mail and the selection belong to. */
  val list get() = if (tab == ALL_MAIL) allMail else mailbox

  // ---- search: the shared tier ladder (core:search) ----
  /** The text typed in the search field; the chips are [filters]. */
  var query by mutableStateOf(""); private set
  var filters by mutableStateOf(SearchFilters()); private set
  val isSearch get() = query.isNotBlank() || !filters.isEmpty
  /**
   * Cached mail on this phone at every keystroke, the server's index while typing (paged), every account's provider on
   * the keyboard's search key. Hits are appended, never re-sorted, and kept on the phone.
   */
  val search = CocoSearch(
    scope = viewModelScope,
    tiers = listOf(
      SearchTiers.device(store, MAIL_APP),
      SearchTiers.index(api.search, store, errorMessage = "Can't reach the server: showing mail on this phone"),
      SearchTiers.upstream(api.search, store, errorMessage = "Couldn't search your mailboxes"),
    ),
    extraKeys = MAIL_QUERY_KEYS,
  )
  val searchState: StateFlow<SearchState<CocoItem>> = search.state

  /** "Search with AI": only ever started by a tap. Kept here, so it survives opening one of its results. */
  val agent = AgenticSearch(
    scope = viewModelScope,
    client = api.agent,
    people = { knownSenders(store.senders(MAIL_APP), accounts.map { it.email }) },
    keep = { store.put(it) },
  )

  /** The typed text and the chips as the one query every search gets. */
  private fun wireQuery() = filters.wire(query, LocalDate.now())

  private fun applySearch() {
    val wire = wireQuery()
    val container = filters.container?.id
    agent.follow(search.key(wire, container))
    search.onQuery(wire, container)
  }

  fun setSearchFilters(f: SearchFilters) { filters = f; applySearch() }

  fun searchWithAi() {
    val wire = wireQuery()
    val container = filters.container?.id
    agent.start(wire, container, search.key(wire, container))
  }

  /** Suggestions for the contact chip: the senders of the mail kept on this phone. */
  suspend fun searchContacts(text: String): List<FilterContact> = withContext(Dispatchers.IO) {
    contactSuggestions(knownSenders(store.senders(MAIL_APP), accounts.map { it.email }), text)
  }

  /** Sidebar sections + unread counts, defined by the server (GET /api/views), held by the shared [Mail.sidebar]. */
  var sidebar by mutableStateOf(Mail.sidebar.sidebar.value ?: FALLBACK_SIDEBAR); private set
  init { viewModelScope.launch { Mail.sidebar.sidebar.collect { sidebar = it ?: FALLBACK_SIDEBAR } } }
  private suspend fun loadViews() { Mail.sidebar.refresh() }
  var accounts by mutableStateOf(if (signedIn) Mail.senders.accounts else emptyList()); private set
  /** What a new mail is written from until another is chosen: a mailbox before an own domain, which has to ask for the address. */
  private val usual get() = accounts.firstOrNull { it.provider != "domain" } ?: accounts.firstOrNull()
  /** [accounts] has been answered by the server at least once, so "none" means none. */
  var accountsLoaded by mutableStateOf(false); private set
  var live by mutableStateOf(false); private set
  var me by mutableStateOf<Me?>(null); private set
  /** Connecting/removing accounts is owner-only on the server; hide it for members. */
  val isOwner get() = me?.kind == "owner"
  /** Adding / reconnecting accounts needs the `connect` permission (the owner always has it). Removing stays owner-only. */
  val canConnect get() = isOwner || me?.scopes?.contains("connect") == true
  /** One-line result of the last connect attempt, shown on Settings / Add account. */
  var notice by mutableStateOf<String?>(null)

  // reading
  /** What the reading screen shows. */
  var conversation by mutableStateOf<Conversation?>(null); private set

  /** Short messages with "Undo", on whichever screen is shown. */
  val messages = SnackbarHostState()
  private fun say(text: String, problem: Boolean = false) { viewModelScope.launch { messages.currentSnackbarData?.dismiss(); messages.showMessage(text, problem) } }
  /** What just happened, and for ten seconds the way back, also when another screen is opened meanwhile. */
  private fun undoable(text: String, onUndo: () -> Unit) {
    viewModelScope.launch {
      messages.currentSnackbarData?.dismiss()
      val answer = withTimeoutOrNull(10_000) { messages.showMessage(text, actionLabel = "Undo", duration = SnackbarDuration.Indefinite) }
      if (answer == SnackbarResult.ActionPerformed) onUndo()
    }
  }

  /**
   * Bodies being fetched (they cost ~1 s on the server), so a prefetch and the tap that follows share one request.
   * Fetched bodies are kept in [Mail.cache] (core:store), not here.
   */
  private val inFlight = HashMap<String, Deferred<FullMessage>>()
  private fun fetch(item: MailItem): Deferred<FullMessage> {
    val k = item.key()
    inFlight[k]?.takeIf { it.isActive }?.let { return it }
    return viewModelScope.async { try { cache.message(item) } finally { inFlight.remove(k) } }.also { inFlight[k] = it }
  }
  /** Called when a finger touches a row: the message is usually loaded (and cached) by the time the tap completes. */
  fun prefetch(item: MailItem) {
    viewModelScope.launch { if (cache.cachedMessage(item.account_id, item.id) == null) runCatching { fetch(item).await() } }
  }

  /** One page of [list]: a smart view (all accounts) or a single account's folder. */
  private suspend fun fetchPage(list: MailList, before: Long?): InboxPage {
    val v = list.view
    val email = accounts.firstOrNull { it.id == v.account }?.email.orEmpty()
    return when {
      v.account == null -> api.inbox(v.key, before)
      v.folderId != null -> api.folderMessages(v.account, v.folderId, email, if (before == null) null else list.cursor)
        .also { list.cursor = it.next }
      else -> api.accountMessages(v.account, v.key, email, before)
    }
  }

  /** Provider-native folders per account, loaded when an account is expanded in the drawer. */
  var folders by mutableStateOf<Map<Int, List<Folder>>>(emptyMap()); private set
  fun loadFolders(account: Int, force: Boolean = false) {
    if (!force && folders.containsKey(account)) return
    viewModelScope.launch {
      try { folders = folders + (account to api.folders(account)) } catch (e: Exception) { fail(e) }
    }
  }

  private var liveJob: Job? = null
  private var update: Job? = null
  private var updateAgain = false

  init {
    if (signedIn) startSession()
    viewModelScope.launch { box.unsent.collect { say(it.message, problem = true) } }
    // Signed in or out anywhere (here, by the server, or the session was revoked): the app follows.
    viewModelScope.launch {
      account.state.collect { s ->
        if (s is AccountState.SignedOut && signedIn) {
          clearSignedInState()
          s.ended?.let { error = it.reason }
        } else if (s is AccountState.SignedIn && !signedIn) onSignedIn()
      }
    }
  }

  private fun loadMe() { viewModelScope.launch { try { me = api.me() } catch (e: Exception) { fail(e) } } }

  private fun fail(e: Throwable) {
    // A 401 here means even a refreshed Coco Auth token was refused: sign out rather than retry forever.
    if (signedIn && e is ApiException && e.isUnauthorized) {
      viewModelScope.launch { logout() }
      error = "Signed out — please sign in again"
      return
    }
    error = if (e is java.io.IOException) NO_CONNECTION else e.message ?: e.toString()
  }

  /** There is a session: a fresh start, and push is registered now. */
  private fun onSignedIn() {
    signedIn = true; error = null
    resetStack(); startSession()
    asked?.let { asked = null; write(it) }
    MailDelivery.register(getApplication())
  }

  /** Loads what every signed-in screen needs (MailApp registers for notifications at start; sign-in does in [onSignedIn]). */
  private fun startSession() { refresh(); loadAccounts(); loadMe() }

  fun openFromPush(account: Int, id: String, from: String?, subject: String?, date: Long) {
    if (!signedIn) return
    resetStack()
    open(MailItem(account_id = account, id = id, from_addr = from, subject = subject, internal_date = date, account_email = accounts.firstOrNull { it.id == account }?.email.orEmpty()))
  }

  /** Tells the server to stop reaching this phone (best effort), then signs out of Coco Auth (best effort logout, then wipe). */
  suspend fun logout() {
    stopLive()
    box.hasUnsaved() // what was written goes to the server; it doesn't stay here
    MailDelivery.letGo(getApplication(), api)
    account.signOut()
    CloudSync.shared.forget()
    box.clear()
    clearSignedInState()
  }

  private fun clearSignedInState() {
    stopLive()
    update?.cancel()
    signedIn = false
    me = null; conversation = null; accounts = emptyList(); accountsLoaded = false; Mail.sidebar.clear()
    mailbox.job?.cancel(); allMail.job?.cancel(); mailbox = MailList(DEFAULT_VIEW); allMail.items.clear(); allMail.loaded = false; allMail.fetched = false; allMail.offline = false
    people = emptyList()
    query = ""; filters = SearchFilters(); search.clear(); agent.forget(); inFlight.clear()
    viewModelScope.launch { cache.clear() }
    resetStack()
  }

  // ---- list ----
  /** Another tab, tapped or swiped to. Leaving search ends it. */
  fun showTab(next: Int) {
    if (tab == SEARCH && next != SEARCH) clearSearch()
    tab = next
  }

  /** A view picked in the sidebar: in the first tab, but all mail has one of its own. */
  fun selectView(v: View) {
    if (v.account == null && v.key == ALL_VIEW.key) return showTab(ALL_MAIL)
    showTab(INBOX)
    if (v == mailbox.view) return
    mailbox.job?.cancel()
    mailbox = MailList(v)
    reload(mailbox)
  }

  /** Typing: the local index only, debounced. Clearing the box (with no filter chosen) returns to the view. */
  fun onQueryChange(q: String) { query = q; applySearch() }

  /** Leaving search: the text, the chips and any AI search go. */
  fun clearSearch() { query = ""; filters = SearchFilters(); search.clear(); agent.reset() }

  /** Enter: also ask every account's provider in parallel and append new hits without re-sorting. */
  fun submitSearch() = search.submit()

  fun loadMoreSearch() = search.loadMore()

  /** Page 1 of both lists again, and the sidebar counts. */
  fun refresh(): List<Job> = listOf(viewModelScope.launch { runCatching { Mail.sidebar.refresh() } }, reload(mailbox), reload(allMail))

  /**
   * Something changed on the server: one refresh at a time, so an older answer never comes after a newer one; what
   * changes meanwhile (several mails archived at once) gets the next.
   */
  private fun changed() {
    updateAgain = true
    if (update?.isActive == true) return
    update = viewModelScope.launch {
      while (updateAgain) {
        delay(80)
        updateAgain = false
        refresh().joinAll()
      }
    }
  }

  /**
   * A list just opened shows its cached copy first (instant, and all there is offline); the items on screen stay until the
   * network answers. One that has been answered before is brought up to date in place, without a spinner and without
   * losing the older mail scrolled to; a provider's own folder, browsed page by page, is left as it is.
   */
  private fun reload(list: MailList): Job {
    if (list.fetched && list.view.folderId != null) return Job().apply { complete() }
    val older = list.job?.takeIf { list.loadingMore } // a next page on its way is still wanted
    if (older == null) list.job?.cancel()
    return viewModelScope.launch {
      older?.join()
      list.refreshing = !list.fetched
      if (!list.loaded) {
        val kept = cache.list(list.view)
        list.items.clear(); list.items.addAll(kept); list.hasMore = false
        list.loaded = kept.isNotEmpty()
      }
      load(list) {
        val page = fetchPage(list, null)
        val open = conversation?.opened?.key.takeIf { backStack.last() is Route.Detail }
        val items = if (list.fetched) joinPage(list.items, page, open) else page.items
        // The end is where it was, unless nothing older than the page is shown.
        if (!list.fetched || !page.hasMore || items.lastOrNull()?.key() == page.items.lastOrNull()?.key()) list.hasMore = page.hasMore
        list.fetched = true
        if (items != list.items.toList()) { list.items.clear(); list.items.addAll(items) }
        cache.putList(list.view, items, append = false)
      }
    }.also { list.job = it }
  }

  fun loadMore(list: MailList) {
    if (!list.hasMore || list.refreshing) return
    if (list.items.isEmpty()) return
    val before = list.job // a quiet refresh finishes first
    list.refreshing = true; list.loadingMore = true
    list.job = viewModelScope.launch {
      before?.join()
      list.refreshing = true; list.loadingMore = true
      load(list) {
        val last = list.items.lastOrNull() ?: return@load
        val page = fetchPage(list, last.internal_date)
        val seen = list.items.map { it.key() }.toSet()
        list.items.addAll(page.items.filter { it.key() !in seen }); list.hasMore = page.hasMore
        cache.putList(list.view, page.items, append = true)
      }
    }
  }

  private suspend fun load(list: MailList, block: suspend () -> Unit) {
    try {
      block()
      list.offline = false; list.loaded = true
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: java.io.IOException) { list.offline = true; list.loaded = true
    } catch (e: Exception) { fail(e) }
    // Not when cancelled: another load of this list has taken over.
    list.refreshing = false; list.loadingMore = false
  }

  fun loadAccounts() = viewModelScope.launch {
    try { accounts = withContext(Dispatchers.IO) { Mail.senders.refresh() }; accountsLoaded = true; settleSender() } catch (e: Exception) { fail(e) }
  }

  fun syncAll() = viewModelScope.launch {
    // Pulled down: from the start again, with the spinner.
    listOf(mailbox, allMail).forEach { it.fetched = false; it.refreshing = true }
    try { accounts.forEach { runCatching { api.sync(it.id) } }; refresh() } catch (e: Exception) { fail(e) }
  }

  fun syncAccount(id: Int) = viewModelScope.launch {
    try { api.sync(id); refresh() } catch (e: Exception) { fail(e) }
  }

  // ---- live updates (only while the app is in the foreground) ----
  fun startLive() {
    if (liveJob?.isActive == true || !signedIn) return
    liveJob = viewModelScope.launch {
      // Whatever happened while there was no connection is asked for when there is one again.
      liveEvents(api) { live = it; if (it) { if (error == NO_CONNECTION) error = null; changed(); syncDrafts() } }.collect { ev ->
        when (ev) {
          LiveEvent.Drafts -> { refreshDrafts(); runCatching { loadViews() } }
          LiveEvent.Accounts -> { loadAccounts(); changed() }
          is LiveEvent.Mailbox -> { changed(); conversation?.takeIf { it.opened.item.account_id == ev.accountId }?.let(::loadConversation) }
        }
      }
    }
    changed() // also when there is no connection to be had
  }

  fun stopLive() { liveJob?.cancel(); liveJob = null; live = false }

  // ---- reading ----
  fun open(item: MailItem) {
    push(Route.Detail(item))
    if (item.unread == 1) markSeen(item, true) // the row is read the moment it is opened, not after the server answers
    show(item)
  }

  /** Shows [item] in the reading screen unless it already is (also after the back stack was restored). */
  fun ensureLoaded(item: MailItem) { if (conversation?.opened?.key != item.key()) show(item) }

  private fun show(item: MailItem) {
    conversation?.let { old -> old.job?.cancel(); old.all.forEach { it.job?.cancel(); it.translation?.dismiss() } }
    val c = Conversation(OpenMail(item)).also { conversation = it }
    load(c.opened)
    loadConversation(c)
  }

  /** The copy kept here at once, then the server's. Without either there is still the mail itself. */
  private fun loadConversation(c: Conversation) {
    c.job?.cancel()
    c.job = viewModelScope.launch {
      if (c.all.size == 1) c.place(cache.thread(c.opened.item))
      try { c.place(cache.loadThread(c.opened.item)) } catch (e: kotlinx.coroutines.CancellationException) { throw e
      } catch (e: Exception) { Log.w("Mail", "Couldn't load the conversation", e) }
    }
  }

  /** Another mail of the conversation is opened where it stands, or folded again. */
  fun fold(mail: OpenMail) {
    mail.unfolded = !mail.unfolded
    if (mail.unfolded && mail.message == null) load(mail)
  }

  /** The cached copy at once (works offline), then the server's. */
  fun load(mail: OpenMail) {
    val item = mail.item
    mail.loading = true; mail.offline = false; mail.failed = null
    fun show(m: FullMessage) {
      if (mail.translation == null) mail.translation = DocumentTranslation(api.translate, Mail.translation, viewModelScope, senderKey(m, item))
      mail.message = m
    }
    mail.job?.cancel()
    mail.job = viewModelScope.launch {
      cache.cachedMessage(item.account_id, item.id)?.let { show(it); mail.loading = false }
      try {
        val m = fetch(item).await()
        show(m)
        if (m.unread) markSeen(item, true)
      } catch (e: kotlinx.coroutines.CancellationException) { throw e
      } catch (e: java.io.IOException) { if (mail.message != null) mail.offline = true else mail.failed = "No connection, and this mail isn't saved on this phone."
      } catch (e: Exception) { if (mail.message == null) mail.failed = e.message ?: e.toString() else fail(e)
      } finally { mail.loading = false }
    }
  }

  private fun patch(item: MailItem, f: (MailItem) -> MailItem) {
    for (list in listOf(mailbox, allMail)) {
      val i = list.items.indexOfFirst { it.key() == item.key() }
      if (i >= 0) list.items[i] = f(list.items[i])
    }
  }

  /** The mail [item] on the reading screen, if it is there. */
  private fun shown(item: MailItem) = conversation?.all?.firstOrNull { it.key == item.key() }
  private fun changeShown(item: MailItem, f: (FullMessage) -> FullMessage) { shown(item)?.let { mail -> mail.message = mail.message?.let(f) } }

  /** Read or unread: the list, the cache and the open message change at once; the server follows and a failure puts it back. */
  fun markSeen(item: MailItem, seen: Boolean) = viewModelScope.launch {
    fun show(seen: Boolean) {
      patch(item) { it.copy(unread = if (seen) 0 else 1) }
      shown(item)?.let { it.item = it.item.copy(unread = if (seen) 0 else 1) }
      changeShown(item) { m -> m.copy(labels = if (seen) m.labels - "UNREAD" else (m.labels - "UNREAD") + "UNREAD") }
    }
    show(seen)
    runCatching { cache.setSeen(item, seen) }
    try {
      api.setSeen(item.account_id, item.id, seen)
      runCatching { loadViews() }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) {
      show(!seen)
      runCatching { cache.setSeen(item, !seen) }
      fail(e)
    }
  }

  fun toggleStar(item: MailItem) = viewModelScope.launch {
    val starred = shown(item)?.message?.starred == true
    try {
      api.move(item.account_id, item.id, if (starred) Move.Unstar else Move.Star)
      val change = { m: FullMessage -> m.copy(labels = if (starred) m.labels - "STARRED" else (m.labels - "STARRED") + "STARRED") }
      changeShown(item, change)
      cache.updateMessage(item, change)
    } catch (e: Exception) { fail(e) }
  }

  /** Leaves the mailing list [item] is from. [onPage] gets the page where the person has to do it, when there is only that. */
  fun unsubscribe(item: MailItem, onPage: (String) -> Unit) = viewModelScope.launch {
    try {
      val r = api.unsubscribe(item.account_id, item.id)
      val page = r.url?.takeIf { r.method == "manual" && Regex("https?://.+", RegexOption.IGNORE_CASE).matches(it) }
      if (page != null) onPage(page)
      else say(r.disabledAlias?.let { "Unsubscribed. $it is now disabled." } ?: "Unsubscribed")
    } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) { say("Couldn't unsubscribe: ${e.message}", problem = true) }
  }

  /** An answer or an import is on its way: the card's buttons wait. */
  var inviteBusy by mutableStateOf(false); private set

  private suspend fun showInvite(item: MailItem, invite: Invite) {
    changeShown(item) { it.copy(invite = invite) }
    runCatching { cache.updateMessage(item) { it.copy(invite = invite) } }
  }

  private fun changeInvite(block: suspend () -> Unit) {
    if (inviteBusy) return
    inviteBusy = true
    viewModelScope.launch {
      try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { fail(e) } finally { inviteBusy = false }
    }
  }

  fun respondInvite(item: MailItem, invite: Invite, response: String) = changeInvite {
    answerInvite(invite, response, { showInvite(item, it) }) { api.respondInvite(item.account_id, item.id, response) }
  }

  fun importInvite(item: MailItem) = changeInvite { showInvite(item, api.importInvite(item.account_id, item.id)) }

  /** The open mail is moved: off the lists and back to them at once; the server follows, and says how to undo it. */
  fun move(item: MailItem, to: Move) {
    back()
    moveAll(listOf(item), to)
  }

  /** Whether mail moved [to] is gone from [list]. */
  private fun leaves(list: MailList, to: Move) = when (to) {
    Move.Star -> false
    Move.Unstar -> list.view.key == "STARRED"
    Move.Archive -> list.view.key.lowercase() !in listOf("all", "archive", "starred", "sent")
    else -> true
  }

  private suspend fun takeOff(list: MailList, items: List<MailItem>) {
    val keys = items.map { it.key() }.toSet()
    list.items.removeAll { it.key() in keys }
    items.forEach { cache.removeFromList(list.view, it) }
  }

  /** The same change to several messages (selection mode). What leaves a list goes at once; the server then says what is really there. */
  fun moveAll(chosen: List<MailItem>, to: Move) = viewModelScope.launch {
    for (l in listOf(mailbox, allMail)) if (leaves(l, to)) takeOff(l, chosen)
    var failure: Exception? = null
    val undo = mutableListOf<Pair<Int, Undo>>()
    for (item in chosen) {
      try {
        api.move(item.account_id, item.id, to)?.let { undo += item.account_id to it }
      } catch (e: kotlinx.coroutines.CancellationException) { throw e
      } catch (e: Exception) { failure = e }
    }
    val failed = failure
    val text = if (chosen.size == 1) to.done else "${to.done}: ${chosen.size} mails"
    when {
      failed is java.io.IOException -> say("No connection: nothing was moved.".takeIf { undo.isEmpty() } ?: "No connection: only some of the mail was moved.", problem = true)
      failed != null -> fail(failed)
      undo.size == chosen.size -> undoable(text) { putBack(undo) }
      else -> say(text)
    }
    refresh()
  }

  private fun putBack(undo: List<Pair<Int, Undo>>) = viewModelScope.launch {
    try { undo.forEach { (account, u) -> api.modify(account, u.id, u.add, u.remove) } } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) { fail(e) }
    refresh()
  }

  /** Read or unread for several messages of the list. */
  fun markAllSeen(chosen: List<MailItem>, seen: Boolean) = chosen.filter { (it.unread == 1) == seen }.forEach { markSeen(it, seen) }

  // ---- accounts ----
  /** Called from the cocomail://connected deep link after browser sign-in. */
  fun handleDeepLink(uri: String?) {
    val link = parseConnectLink(uri) ?: return
    if (link.ok) { notice = "Connected ${link.email ?: "account"}"; accountConnected() }
    else notice = "Could not connect: ${link.message ?: "unknown error"}"
  }

  /** Called after a successful connect: reload accounts + lists and return to Settings. */
  fun accountConnected() {
    loadAccounts(); refresh()
    resetStack(); showTab(SETTINGS)
  }

  fun removeAccount(id: Int) = viewModelScope.launch {
    try { api.removeAccount(id); loadAccounts(); refresh() } catch (e: Exception) { fail(e) }
  }

  // ---- writing ----
  var people by mutableStateOf(Mail.addresses.people); private set
  fun loadPeople() = viewModelScope.launch {
    people = Mail.addresses.people
    try { withContext(Dispatchers.IO) { Mail.addresses.refresh() }; people = Mail.addresses.people } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) { Log.w("Mail", "Couldn't load the contacts", e) } // what was typed always counts
  }

  /** A mail another app asked for, or a link, before anyone was signed in. */
  private var asked: Draft? = null

  /** The new mail that was opened before any account was known. */
  private var senderless: String? = null

  /** Opens a new mail, [draft], to write it. */
  fun write(draft: Draft) {
    if (!signedIn) { asked = draft; return }
    val from = usual?.id
    if (from == null) senderless = draft.id
    push(Route.Compose(draft.copy(account = from)))
  }

  /** It gets its sender now. An answer without one doesn't: there the person has to choose ([sentBy]). */
  private fun settleSender() {
    val i = backStack.lastIndex
    val route = backStack[i] as? Route.Compose ?: return
    val from = usual?.id ?: return
    if (route.draft.id != senderless) return
    senderless = null
    backStack[i] = Route.Compose((box.find(route.draft.id) ?: route.draft).copy(account = from))
  }

  /** The addresses in use at the own domain [account]: those kept here at once, then the server's. */
  fun ownAddresses(account: Int) = flow {
    emit(Mail.senders.own(account))
    try { emit(Mail.senders.refreshOwn(account)) } catch (e: java.io.IOException) { Log.w("Mail", "Couldn't load the addresses", e)
    } catch (e: ApiException) { Log.w("Mail", "Couldn't load the addresses", e) } // any address can still be typed
  }.flowOn(Dispatchers.IO)

  fun reply(item: MailItem, m: FullMessage, all: Boolean) = push(Route.Compose(replyTo(item, m, all, sentAt(item)).sentBy(accounts, item.account_id, item, m)))
  fun forward(item: MailItem, m: FullMessage) = push(Route.Compose(forwardOf(item, m, sentAt(item)).sentBy(accounts, item.account_id, item, m)))
  private fun sentAt(item: MailItem) = CocoTime.full(item.internal_date, calendar = settings.calendar.value)

  /** A draft of the list, to go on with. One on its way is stopped first. */
  fun resume(draft: Draft) = viewModelScope.launch {
    when (draft.state) {
      "draft" -> push(Route.Compose(draft))
      "sending" -> say("This one is being sent.")
      else -> takeBack(draft.id)
    }
  }

  private suspend fun takeBack(id: String) {
    try { push(Route.Compose(box.cancel(id))) } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: java.io.IOException) { say("No connection: it can't be taken back now.", problem = true)
    } catch (e: Exception) { say(e.message ?: "It can't be taken back.", problem = true) }
  }

  /** Leaves the form: what was written stays a draft; one that was emptied goes, one that was never touched was never there. */
  fun leaveCompose(draft: Draft) {
    back()
    val kept = box.find(draft.id) ?: return
    if (draft.isBlank) return box.discard(draft.id)
    say("Saved in Drafts")
    if (kept.rev == 0 || kept.content != draft.content) OutboxWorker.start(getApplication())
    syncDrafts()
  }

  fun discardDraft(draft: Draft) { back(); box.discard(draft.id) }

  /** Sent from here on, also without a connection: it waits in the box, and [OutboxWorker] sends it even if the app is closed. */
  fun send(draft: Draft) {
    box.send(draft)
    back()
    undoable("Sending…") { viewModelScope.launch { takeBack(draft.id) } }
    OutboxWorker.start(getApplication())
    viewModelScope.launch {
      if (!box.sync() && box.find(draft.id)?.state == "waiting")
        undoable("No connection. It goes out as soon as there is one.") { viewModelScope.launch { takeBack(draft.id) } }
      else refreshDrafts()
    }
  }

  private fun syncDrafts() = viewModelScope.launch { if (box.sync()) refreshDrafts() }
  private suspend fun refreshDrafts() {
    try { box.refresh() } catch (e: kotlinx.coroutines.CancellationException) { throw e
    } catch (e: Exception) { Log.w("Mail", "Couldn't ask for the drafts", e) }
  }
}

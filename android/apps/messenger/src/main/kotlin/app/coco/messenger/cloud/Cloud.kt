package app.coco.messenger.cloud

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import app.coco.core.ai.SentTranslations
import app.coco.core.ai.TranslationMemory
import app.coco.core.ai.TranslationPrefs
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudSync as OwnServer
import app.coco.core.common.InstallationId
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.network.LiveUpdates
import app.coco.core.network.ShownScreens
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistrar
import app.coco.core.settings.SavedSettings
import app.coco.core.store.CocoStore
import app.coco.core.ui.Looks
import app.coco.core.ui.SidebarController
import app.coco.messenger.CocoApp
import app.coco.messenger.data.Attachment
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.Change
import app.coco.messenger.data.ChatLook
import app.coco.messenger.data.Field
import app.coco.messenger.data.Marks
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneInbox
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.Reminder
import app.coco.messenger.data.ScheduledText
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.data.toChatMessage
import app.coco.messenger.mms.MmsFiles
import app.coco.messenger.mms.MmsPictures
import app.coco.messenger.mms.MmsSender
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.notify.SMS_APP
import app.coco.messenger.sms.SmsSender
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * What the app shows and does. Without an account that is this phone's SMS and what the person did with them
 * ([PhoneInbox], [PhoneState]), as the line [PHONE]. Once registered it is the server's: one inbox across every phone and SIM
 * the signed-in user can read, of which the last sidebar and lists are kept, so the app opens instantly. Either way
 * what is done here is written to the phone first and shows at once; the server hears of it when it can ([Unsent]).
 */
object Cloud {
  private const val TAG = "Cloud"
  private val json = CocoJson

  private val _registered = MutableStateFlow(false)
  val registered: StateFlow<Boolean> = _registered.asStateFlow()

  /** The drawer (GET /api/v1/views) and the selected view, kept for offline starts: the shared core:ui controller. */
  lateinit var sidebar: SidebarController
    private set

  /** How translation behaves on this phone (core:ai): the language to translate into and the always / never rules. */
  lateinit var translation: TranslationPrefs
    private set

  /** The translations kept on this phone: chats and the list show them at once, offline too. */
  lateinit var translations: TranslationMemory
    private set

  /** What was typed for messages sent translated. */
  lateinit var sentTranslations: SentTranslations
    private set

  /** The lists as they were loaded. */
  private val _lists = MutableStateFlow<Map<String, ConversationList>>(emptyMap())

  /** What the server hasn't heard yet ([PhoneState.changes]). */
  private val _changes = MutableStateFlow<List<Change>>(emptyList())
  val changes: StateFlow<List<Change>> = _changes.asStateFlow()

  /** Texts to be sent later ([PhoneState.scheduled]). */
  private val _scheduled = MutableStateFlow<List<ScheduledText>>(emptyList())
  val scheduled: StateFlow<List<ScheduledText>> = _scheduled.asStateFlow()

  /** What [PhoneState] keeps of how chats look and sound, of what is blocked and of reminders. */
  private val _looks = MutableStateFlow<Map<String, ChatLook>>(emptyMap())
  val looks: StateFlow<Map<String, ChatLook>> = _looks.asStateFlow()
  private val _blocked = MutableStateFlow<List<Blocked>>(emptyList())
  val blocked: StateFlow<List<Blocked>> = _blocked.asStateFlow()
  private val _reminders = MutableStateFlow<List<Reminder>>(emptyList())
  val reminders: StateFlow<List<Reminder>> = _reminders.asStateFlow()

  /** Conversations hidden while their spam waits out the undo window. */
  private val hiding = MutableStateFlow<Set<String>>(emptySet())

  /** The lists with everything done on this phone. */
  lateinit var lists: StateFlow<Map<String, ConversationList>>
    private set

  private val _lines = MutableStateFlow<List<Line>>(emptyList())
  val lines: StateFlow<List<Line>> = _lines.asStateFlow()

  /** Something changed (push, local SMS, an action): the screens in sight refetch. */
  private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  val screens = ShownScreens(changed)

  fun notifyChanged() {
    version.incrementAndGet()
    changed.tryEmit(Unit)
  }

  /** One for the whole sign-in: it remembers up to which change this phone is current. */
  @Volatile private var live: LiveUpdates? = null

  /** While the app is on screen: what changes on any device shows here at once. In the background the sync push does it. */
  suspend fun followLive(context: Context) {
    val updates = live ?: api(context).live(screens::connected).also { live = it }
    updates.run { screens.refreshAll() }
  }

  @Volatile private var client: CloudApi? = null
  private var loadedCache = false

  fun init(context: Context) {
    val scope = (context.applicationContext as CocoApp).scope
    val config = CloudConfig(context)
    // A registration only counts with a Coco Auth session (CocoApp drops a leftover one).
    _registered.value = config.isRegistered && CocoAuth.account.isSignedIn
    if (_registered.value) config.belongsTo(CocoAuth.account.user!!)
    lists = combine(_lists, _changes, hiding) { lists, changes, hidden ->
      lists.mapValues { (view, l) -> l.with(changes).let { if (hidden.isEmpty() || view == "drafts") it else it.copy(items = it.items.filter { i -> i.id !in hidden }) } }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    sidebar = SidebarController(SharedPreferencesStore(context, "sidebar"), defaultView = "inbox") {
      if (_registered.value) api(context).views() else phoneInbox(context).views(SimLines.discover(context))
    }
    translation = TranslationPrefs(SharedPreferencesStore(context, "translation"))
    translations = TranslationMemory(File(context.noBackupFilesDir, "translations"), max = 2_000)
    sentTranslations = SentTranslations(SharedPreferencesStore(context, "sentTranslations"))
    loadCache(context)
    // The selected view's last copy is read at once, so the first frame of the app already has a list to draw.
    scope.launch {
      launch { PhoneState.get(context).changes.collect { _changes.value = it } }
      launch { PhoneState.get(context).scheduled.collect { _scheduled.value = it } }
      launch { PhoneState.get(context).looks.collect { _looks.value = it } }
      launch { PhoneState.get(context).blocked.collect { _blocked.value = it } }
      launch { PhoneState.get(context).reminders.collect { _reminders.value = it } }
      if (_registered.value) showCachedList(context, sidebar.selected.value)
      followSettings(context)
    }
  }

  @Volatile private var saved: SavedSettings? = null

  /** What the person set, kept on their server too. */
  fun savedSettings(context: Context): SavedSettings = saved ?: synchronized(this) {
    saved ?: SavedSettings(
      SharedPreferencesStore(context, "saved-settings"),
      MessengerSettings(PhoneState.get(context), CloudConfig(context), translation) { Looks.change(context.applicationContext, it) },
    ).also { saved = it }
  }

  /** Whatever changes a setting, the server hears of it a moment later. */
  private suspend fun followSettings(context: Context) {
    val phone = PhoneState.get(context)
    merge(PrefsStore.current, Looks.current, translation.settings, phone.looks, phone.blocked, spamFilterSet).collectLatest {
      delay(1_000) // a finger on a slider changes it many times
      if (savedSettings(context).changed().isNotEmpty()) CloudSync.saveSettings(context)
    }
  }

  private val spamFilterSet = MutableStateFlow(0)

  fun setSpamFilter(context: Context, on: Boolean) {
    CloudConfig(context).spamFilter = on
    spamFilterSet.update { it + 1 }
  }

  /**
   * Called right after Coco Auth sign-in (app "messenger"): registers this phone as a device of the signed-in user,
   * with how to reach it, so notifications work at once. The server knows the phone by [InstallationId], so signing in
   * again updates the same device instead of adding another. If this fails the sign-in is undone, so "signed in" always
   * means "registered". It is seen through even when the page somebody signed in on is gone meanwhile.
   */
  suspend fun connect(context: Context) {
    val app = context.applicationContext as CocoApp
    app.scope.async {
      try {
        register(app)
      } catch (e: Exception) {
        CocoAuth.account.signOut()
        throw e
      }
    }.await()
  }

  private suspend fun register(app: Context) {
    val config = CloudConfig(app)
    settleOwner(app, config)
    val name = Build.MODEL ?: "Android phone"
    var push = CocoPush.registration()
    val res = try {
      api(app).register(name, InstallationId.of(app), push)
    } catch (e: ApiException) {
      // This server can't deliver the chosen transport: signing in works all the same, Settings says it.
      if (PushRegistrar.unsupported(e) == null) throw e
      push = null
      api(app).register(name, InstallationId.of(app), null)
    }
    val user = CocoAuth.account.user!!
    if (config.owner != accountKey(user)) clearCache(app)
    config.belongsTo(user)
    config.saveRegistration(res.deviceId)
    savedSettings(app).tellAgain()
    CocoPush.registered(app, push, res.pushTransports)
    if (push == null) CloudSync.sendPush(app) // no address yet (Google gave none): the worker asks again
    showNothing()
    _registered.value = true
    CloudSync.syncNow(app) // the SMS, then what was done with them
    CloudSync.sendChanges(app)
    notifyChanged()
  }

  /** Whose something is: the first user of every server is number 1, so the server's address is part of it. */
  private fun accountKey(user: AuthUser) = "${user.id}@${CocoAuth.account.servers.authUrl}"

  private fun CloudConfig.belongsTo(user: AuthUser) {
    owner = accountKey(user)
    ownerName = user.username
  }

  /** The question whether what is kept on this phone goes to the account that signs in now, when it was [owner]'s. */
  class OtherAccounts(val owner: String, val signedInAs: String, val unsent: Boolean) {
    internal val reply = CompletableDeferred<Boolean>()
    fun answer(keep: Boolean) { reply.complete(keep) }
    /** Signs out again; everything stays as it was. */
    fun cancel() { reply.completeExceptionally(IllegalStateException("You weren't signed in, and nothing changed.")) }
  }

  private val _otherAccounts = MutableStateFlow<OtherAccounts?>(null)
  val otherAccounts: StateFlow<OtherAccounts?> = _otherAccounts.asStateFlow()

  private suspend fun settleOwner(context: Context, config: CloudConfig) {
    val phone = PhoneState.get(context)
    val user = CocoAuth.account.user!!
    if (config.owner == null || config.owner == accountKey(user)) return
    var keep = false
    if (!phone.isEmpty()) {
      val question = OtherAccounts(config.ownerName.orEmpty(), user.username, unsent = phone.changes.value.isNotEmpty())
      _otherAccounts.value = question
      keep = try { question.reply.await() } finally { _otherAccounts.value = null }
      if (keep) phone.release() else forgetOwn(phone)
    }
    if (!keep) savedSettings(context).forgetWhen()
    config.owner = null
  }

  private fun forgetOwn(phone: PhoneState) {
    phone.clear()
    sentTranslations.clear()
  }

  /**
   * Signs this phone out: sends what the server hasn't heard and tells it that this phone goes (best effort, so its lines
   * show offline right away and nothing waits for this phone), then signs out of Coco Auth. What was done with this
   * phone's own conversations stays, as on a phone without an account, unless the person wants to [remove] it.
   */
  suspend fun disconnect(context: Context, remove: Boolean) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val deviceId = CloudConfig(app).deviceId
    if (deviceId != null && CocoAuth.account.isSignedIn) {
      runCatching {
        withTimeout(5_000) {
          Unsent.send(app, api(app))
          runCatching { savedSettings(app).sync(app, api(app)) }.onFailure { if (it is CancellationException) throw it }
          api(app).removeDevice(deviceId)
        }
      }.onFailure { Log.w(TAG, "Couldn't remove this phone on the server", it) }
    }
    forgetRegistration(app, ended = false)
    if (remove) {
      forgetOwn(PhoneState.get(app))
      savedSettings(app).forgetWhen()
    }
    CocoAuth.account.signOut()
    OwnServer.shared.forget()
  }

  /**
   * This phone is no longer a device of the account. When the server [ended] the session, everything stays for the next
   * sign-in, also what wasn't sent; otherwise only what is this phone's own stays, and belongs to no account.
   */
  fun forgetRegistration(context: Context, ended: Boolean) {
    CloudSync.cancelQueued(context)
    val config = CloudConfig(context)
    config.clearRegistration()
    CocoPush.signedOut(context)
    live = null
    if (!ended) {
      clearCache(context)
      translations.clear()
      PhoneState.get(context).release()
      config.owner = null
    }
    _registered.value = false
    showNothing()
    notifyChanged()
  }

  /** The lists and the drawer of before don't fit any more: the screens load theirs. */
  private fun showNothing() {
    _lists.value = emptyMap()
    phone = null
    sidebar.clear()
    if (!_registered.value) _lines.value = emptyList()
  }

  /** The client for the messenger server, authenticated with the Coco Auth session. */
  fun api(context: Context): CloudApi {
    check(CocoAuth.account.isSignedIn) { "Sign in in Settings first" }
    return client ?: synchronized(this) {
      client ?: CloudApi({ CocoAuth.account.servers.serverUrl }, CocoAuth.account, translations).also { client = it }
    }
  }

  // ---------- Cache ----------

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("cloud_cache", Context.MODE_PRIVATE)

  private fun loadCache(context: Context) {
    if (loadedCache) return
    loadedCache = true
    val p = prefs(context)
    runCatching { p.getString("lines", null)?.let { _lines.value = json.decodeFromString<List<Line>>(it) } }
  }

  private fun clearCache(context: Context) {
    prefs(context).edit { clear() }
    ThreadCache.clear(context)
    MmsFiles.forgetKept(context)
    _lines.value = emptyList()
  }

  // ---------- This phone's SMS, without an account ----------

  /** Goes up with every change on this phone. */
  private val version = AtomicLong()
  private val phoneLock = Mutex()
  @Volatile private var phone: Pair<Long, PhoneInbox>? = null

  private suspend fun phoneInbox(context: Context): PhoneInbox = withContext(Dispatchers.IO) {
    phoneLock.withLock {
      val now = version.get()
      phone?.takeIf { it.first == now }?.second ?: PhoneState.get(context).let { state ->
        PhoneInbox(SmsRepository(context).all(), state.marks(), state.hidden(), state.drafts())
      }.also { phone = now to it }
    }
  }

  /** Whether [lineId] is a SIM of this phone. */
  fun isOwn(context: Context, lineId: Int) = lineId == PHONE || SimLines.subIdFor(context, lineId) != null

  /** This phone's SMS of a conversation, newest last. */
  private fun ownMessages(context: Context, lineId: Int, key: String): List<SmsMessage> =
    SmsRepository(context).messagesForKey(key, Int.MAX_VALUE).filter { lineId == PHONE || SimLines.lineFor(context, it.subId) == lineId }

  // ---------- Reading ----------

  suspend fun refreshViews(context: Context) = withContext(Dispatchers.IO) {
    // What the server hasn't heard would come back undone in its counts. The phone's own have it already.
    sidebar.refresh(accept = { !_registered.value || sidebar.sidebar.value == null || hiding.value.isEmpty() && Unsent.allHeard(PhoneState.get(context).changes.value) })
  }

  suspend fun refreshLines(context: Context) = withContext(Dispatchers.IO) {
    val l = api(context).lines()
    _lines.value = l
    prefs(context).edit { putString("lines", json.encodeToString(l)) }
  }

  /**
   * Reloads the first page of [view] (keeps it fresh). A list not shown yet in this run first shows its copy kept on
   * the phone (core:store): instant, and all there is offline.
   */
  suspend fun refreshList(context: Context, view: String) = withContext(Dispatchers.IO) {
    if (!_registered.value) {
      val own = phoneInbox(context).list(view, SimLines.discover(context))
      if (!_registered.value) _lists.update { it + (view to own) }
      return@withContext
    }
    showCachedList(context, view)
    val list = api(context).conversations(view)
    _lists.update { lists ->
      // Keep pages already scrolled into (older than the fresh first page), so the list doesn't jump back.
      val old = lists[view]
      val freshIds = list.items.map { it.id }.toSet()
      val cutoff = list.items.filter { !it.pinned }.minOfOrNull { it.lastDate }
      val older = if (old != null && list.hasMore && cutoff != null && old.items.size > list.items.size) {
        old.items.filter { it.id !in freshIds && !it.pinned && it.lastDate < cutoff }
      } else emptyList()
      lists + (view to if (older.isEmpty()) list else list.copy(items = list.items + older, next = old!!.next, hasMore = old.hasMore))
    }
    saveList(context, view)
  }

  suspend fun loadMore(context: Context, view: String) = withContext(Dispatchers.IO) {
    val next = _lists.value[view]?.next ?: return@withContext
    val more = api(context).conversations(view, before = next)
    _lists.update { lists ->
      val current = lists[view] ?: return@update lists
      if (current.next != next) return@update lists // refreshed meanwhile
      val seen = current.items.map { it.id }.toSet()
      lists + (view to more.copy(items = current.items + more.items.filter { i -> i.id !in seen }))
    }
    saveList(context, view)
  }

  /** Puts the copy of [view] kept on the phone (core:store) into [lists], unless a list is already there. */
  fun showCachedList(context: Context, view: String) {
    if (_lists.value.containsKey(view)) return
    val cached = runCatching { CocoStore.get(context).value(SMS_APP, listKey(view))?.let { json.decodeFromString<ConversationList>(it) } }.getOrNull() ?: return
    _lists.update { if (it.containsKey(view)) it else it + (view to cached) }
  }

  /** Every conversation list loaded is kept on the phone, with the pages scrolled into. */
  private fun saveList(context: Context, view: String) {
    val list = _lists.value[view] ?: return
    runCatching { CocoStore.get(context).putValue(SMS_APP, listKey(view), json.encodeToString(list)) }
      .onFailure { Log.w(TAG, "Couldn't cache $view", it) }
  }

  private fun listKey(view: String) = "list:$view"

  suspend fun thread(context: Context, lineId: Int, key: String, address: String, trash: Boolean = false): ThreadResponse =
    withContext(Dispatchers.IO) {
      if (lineId == PHONE) phoneInbox(context).chat(key, address, trash, CloudConfig(context).deviceId ?: MessengerItems.LOCAL)
      else api(context).thread(lineId, key, trash).also { if (!trash) ThreadCache.put(context, it) }
    }

  /** Fetches a conversation into the cache (when its notification is posted), so Peek opens instantly. */
  suspend fun prefetchThread(context: Context, lineId: Int, key: String) {
    runCatching { thread(context, lineId, key, key) }.onFailure { Log.w(TAG, "Prefetch failed", it) }
  }

  /**
   * What to show for a conversation right now, without the network: the cached cloud copy merged with this phone's
   * own SMS for it (so a message that just arrived shows before it's uploaded). Null if nothing is known yet.
   */
  /** Main-thread safe: only what's already in memory (prefetched when the notification was posted). */
  fun memorySnapshot(lineId: Int, key: String): ThreadResponse? = ThreadCache.peek(lineId, key)

  /** Reads disk and the SMS database: call off the main thread. */
  fun localSnapshot(context: Context, lineId: Int, key: String, address: String): ThreadResponse? =
    mergeLocal(context, ThreadCache.get(context, lineId, key), lineId, key, address)

  /** Adds this phone's SMS for the conversation that the cloud copy doesn't have yet (same ids: "deviceId:localId"). */
  fun mergeLocal(context: Context, cloud: ThreadResponse?, lineId: Int, key: String, address: String): ThreadResponse? {
    if (SimLines.subIdFor(context, lineId) == null) return cloud
    val deviceId = CloudConfig(context).deviceId ?: return cloud
    val hidden = PhoneState.get(context).hidden()
    val local = SmsRepository(context).messagesForKey(key)
      .filter { SimLines.lineFor(context, it.subId) == lineId && hidden[it.id]?.date != it.date }
      .map { it.toChatMessage(deviceId) }
    if (local.isEmpty()) return cloud
    val base = cloud ?: ThreadResponse(
      conversation = ConversationInfo(
        id = conversationId(lineId, key), lineId = lineId, line = "", lineOnline = true, canSend = true, canOrganize = true,
        address = address, addressKey = key, unread = local.count { !it.fromMe }, readUntil = 0, starred = false,
        pinned = false, archived = false,
      ),
      messages = emptyList(),
      pending = emptyList(),
      hasMore = false,
    )
    val byId = LinkedHashMap<String, CloudMessage>()
    base.messages.forEach { byId[it.id] = it }
    // Local rows are fresher for status (sending -> sent) and have the pictures, cloud rows know spam.
    local.forEach { l -> byId[l.id] = byId[l.id]?.let { c -> c.copy(date = l.date, type = l.type, status = l.status, body = l.body, sender = l.sender, attachments = l.attachments, fetch = l.fetch) } ?: l }
    val oldest = base.messages.firstOrNull()?.date ?: Long.MIN_VALUE
    val merged = byId.values.filter { cloud == null || it.date >= oldest || !base.hasMore }.sortedBy { it.date }
    return base.copy(messages = merged)
  }

  // ---------- What the person does ----------

  /** Opening a conversation reads it at once: the list and the drawer counts change on the tap. */
  fun markOpened(context: Context, item: ConversationItem) {
    if (item.unread <= 0) return
    val app = context.applicationContext
    (app as CocoApp).scope.launch { setState(app, item.lineId, item.addressKey, StateRequest(read = true)) }
  }

  /** Read, star, archive, pin: kept on this phone and shown at once; the server hears of it as soon as it can. */
  suspend fun setState(context: Context, lineId: Int, key: String, state: StateRequest) = withContext(Dispatchers.IO) {
    val phone = PhoneState.get(context)
    val now = System.currentTimeMillis()
    val id = conversationId(lineId, key)
    val shown = lists.value.values.flatMap { it.items }.filter { it.id == id }
    // Up to what was there: sent later, it mustn't read what came in between. (Another phone's clock may be ahead.)
    val until = state.until ?: maxOf(now, shown.maxOfOrNull { it.lastDate } ?: 0)
    if (isOwn(context, lineId)) {
      val messages = if (state.archived == true || state.read == false) shownIncoming(phone, ownMessages(context, lineId, key)) else emptyList()
      val old = phone.marks(key)
      val new = old.copy(
        starred = state.starred ?: old.starred,
        pinnedAt = when (state.pinned) { true -> old.pinnedAt ?: now; false -> null; null -> old.pinnedAt },
        archivedAt = when (state.archived) { true -> messages.lastOrNull()?.date ?: 0; false -> null; null -> old.archivedAt },
      )
      if (new != old) phone.setMarks(key, new)
      if (state.read == false) messages.lastOrNull()?.let { SmsRepository(context).markUnread(it.id) }
    }
    if (state.read == true) markLocalRead(context, lineId, key, until)

    fun changed(field: Field, value: String) = phone.changed(lineId, key, key, field, if (lineId == PHONE) "" else value, now)
    state.starred?.let { changed(Field.Starred, "$it") }
    state.pinned?.let { changed(Field.Pinned, "$it") }
    state.archived?.let { changed(Field.Archived, "$it") }
    if (lineId != PHONE) state.read?.let { changed(Field.Read, if (it) "$until" else "false") }

    if (lineId != PHONE && state.read != null && shown.isNotEmpty()) {
      val wasUnread = shown.any { it.unread > 0 }
      // Drawer counts are unread conversations: one fewer (or more) in each view the conversation is in.
      if (state.read != !wasUnread) adjustCounts(viewsOf(shown.first()), if (state.read) -1 else 1)
    }
    if (lineId != PHONE && state.archived != null && shown.any { it.unread > 0 && it.archived != state.archived }) adjustCounts(setOf("inbox"), if (state.archived) -1 else 1)
    tellServer(context, lineId)
  }

  /** Those that are neither spam nor in the trash. */
  internal fun shownIncoming(phone: PhoneState, messages: List<SmsMessage>): List<SmsMessage> {
    val hidden = phone.hidden()
    return messages.filter { it.isIncoming && hidden[it.id]?.date != it.date }
  }

  /** Something was done with a conversation on [lineId]: the server hears of it now, or when there is one again. */
  private fun tellServer(context: Context, lineId: Int) {
    if (lineId == PHONE) notifyChanged() // its lists are made anew
    if (!_registered.value) return
    val app = context.applicationContext
    if (lineId == PHONE) return CloudSync.syncNow(app)
    CloudSync.sendChanges(app) // the net under the attempt right now
    (app as CocoApp).scope.launch { runCatching { Unsent.send(app, api(app)) }.onFailure { Log.w(TAG, "Not sent yet", it) } }
  }

  /** The server has [change]: the lists loaded before say so too. */
  internal fun heard(change: Change) = _lists.update { lists -> lists.mapValues { (_, l) -> l.with(listOf(change)) } }

  /** What another device did with a conversation on one of this phone's lines, kept here as well. */
  fun keepMarks(context: Context, s: StateChange) {
    if (SimLines.subIdFor(context, s.lineId) == null) return
    val phone = PhoneState.get(context)
    val waiting = phone.changes.value.filter { it.key == s.addressKey && (it.line == PHONE || it.line == s.lineId) }.map { it.field }.toSet()
    val old = phone.marks(s.addressKey)
    val new = Marks(
      starred = if (Field.Starred in waiting) old.starred else s.starred,
      pinnedAt = if (Field.Pinned in waiting) old.pinnedAt else if (s.pinned) old.pinnedAt ?: s.updatedAt else null,
      archivedAt = if (Field.Archived in waiting) old.archivedAt else s.archivedAt,
    )
    if (new != old) phone.setMarks(s.addressKey, new)
  }

  /** The drafts of this phone's lines as the server has them, wherever they were written, except what it hasn't heard yet. */
  suspend fun keepDrafts(context: Context, api: CloudApi) {
    val phone = PhoneState.get(context)
    val asked = System.currentTimeMillis()
    val list = api.conversations("drafts", limit = 100)
    val theirs = list.items.filter { it.draft != null && isOwn(context, it.lineId) }.associateBy { it.addressKey }
    val waiting = phone.changes.value.filter { it.field == Field.Draft }.map { it.key }.toSet()
    val ours = phone.drafts().associateBy { it.key }
    for (key in theirs.keys + ours.keys) {
      val old = ours[key]
      val new = theirs[key]
      if (key in waiting || old != null && old.updatedAt >= asked || new == null && list.hasMore || new?.draft == old?.body) continue
      phone.setDraft(key, new?.address ?: old!!.address, new?.draft.orEmpty(), new?.lastDate ?: asked)
    }
  }

  /** The views with a count that a conversation is in. */
  private fun viewsOf(c: ConversationItem) = setOfNotNull("inbox".takeIf { !c.archived }, "unread", "line:${c.lineId}", "starred".takeIf { c.starred })

  /** Adds [delta] to the drawer's unread-conversation counts of [affected] views. */
  private fun adjustCounts(affected: Set<String>, delta: Int) {
    sidebar.update { v ->
      v.copy(groups = v.groups.map { g ->
        g.copy(views = g.views.map { sv ->
          if (sv.id in affected && sv.unread != null) sv.copy(unread = maxOf(0, sv.unread!! + delta)) else sv
        })
      })
    }
  }

  // ---------- Spam with undo ----------

  /** Snackbar-style messages for the UI (e.g. an action that failed in the background). */
  private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
  val notices: SharedFlow<String> = _notices.asSharedFlow()

  fun notice(text: String) {
    _notices.tryEmit(text)
  }

  private class PendingSpam(val items: List<ConversationItem>, var job: Job? = null)

  @Volatile private var pendingSpam: PendingSpam? = null

  /** The conversations disappear now, and are marked spam after [delayMs] unless [undoSpam] is called first. */
  fun spamWithUndo(context: Context, items: List<ConversationItem>, delayMs: Long = 5_000) {
    val app = context.applicationContext
    val scope = (app as CocoApp).scope
    pendingSpam?.let { p ->
      p.job?.cancel()
      scope.launch { commit(app, p) }
    }
    val p = PendingSpam(items)
    hiding.update { it + items.map { i -> i.id } }
    items.forEach { countUnread(it, -1) }
    pendingSpam = p
    p.job = scope.launch {
      delay(delayMs)
      commit(app, p)
    }
  }

  /** Shows the conversations of the last [spamWithUndo] again, if there is still time. */
  fun undoSpam() {
    val p = pendingSpam ?: return
    p.job?.cancel()
    pendingSpam = null
    hiding.update { it - p.items.map { i -> i.id }.toSet() }
    p.items.forEach { countUnread(it, 1) }
    notifyChanged()
  }

  private fun countUnread(item: ConversationItem, delta: Int) {
    if (item.unread > 0) adjustCounts(viewsOf(item), delta)
  }

  private suspend fun commit(app: Context, p: PendingSpam) {
    if (pendingSpam === p) pendingSpam = null
    for (item in p.items) {
      setSpam(app, item.lineId, item.addressKey, true)
      hiding.update { it - item.id }
    }
  }

  /** Reading on any client also clears this phone's notifications and its own SMS database's unread flags. */
  fun markLocalRead(context: Context, lineId: Int, key: String, until: Long) {
    CocoNotifier.cancelThread(context, conversationId(lineId, key), until)
    if (!isOwn(context, lineId)) return
    val repo = SmsRepository(context)
    val ids = repo.unreadIncoming()
      .filter { addressKey(it.address) == key && it.date <= until && (lineId == PHONE || SimLines.lineFor(context, it.subId) == lineId) }
      .map { it.id }
    repo.markRead(ids)
  }

  suspend fun setSpam(context: Context, lineId: Int, key: String, spam: Boolean) {
    if (!spam) withContext(Dispatchers.IO) { PhoneState.get(context).unblock(key) }
    move(context, lineId, key, Field.Spam, spam)
  }

  /** What they write from now on goes to Spam without a sound, and what they wrote goes there too. */
  suspend fun block(context: Context, lineId: Int, key: String, address: String) {
    withContext(Dispatchers.IO) { PhoneState.get(context).block(Blocked(key, address, word = false)) }
    setSpam(context, lineId, key, true)
  }

  suspend fun setLook(context: Context, key: String, change: (ChatLook) -> ChatLook) = withContext(Dispatchers.IO) { PhoneState.get(context).setLook(key, change) }

  suspend fun setTrashed(context: Context, lineId: Int, key: String, trashed: Boolean) = move(context, lineId, key, Field.Trashed, trashed)

  /** In or out of Spam or Trash, with what is there now; later messages are none of either. */
  private suspend fun move(context: Context, lineId: Int, key: String, field: Field, on: Boolean) = withContext(Dispatchers.IO) {
    val phone = PhoneState.get(context)
    if (isOwn(context, lineId)) {
      val messages = ownMessages(context, lineId, key)
      if (field == Field.Spam) phone.hide(messages, spam = on, told = lineId != PHONE)
      else phone.hide(messages, trashed = on, told = lineId != PHONE)
    }
    if (field == Field.Spam) phone.trust(key, !on)
    if (on) CocoNotifier.cancelThread(context, conversationId(lineId, key))
    if (lineId == PHONE) {
      val id = conversationId(lineId, key)
      _lists.update { lists -> lists.mapValues { (_, l) -> l.copy(items = l.items.filter { it.id != id }) } } // until they are made anew
    } else {
      if (on) {
        ThreadCache.forget(context, lineId, key)
        // Not one that is hidden already ([spamWithUndo] counted it).
        val id = conversationId(lineId, key)
        if (id !in hiding.value) lists.value.values.flatMap { it.items }.firstOrNull { it.id == id }?.let { countUnread(it, -1) }
      }
      phone.changed(lineId, key, key, field, "$on", System.currentTimeMillis())
    }
    tellServer(context, lineId)
  }

  // ---------- Sending ----------

  /**
   * Sends through [lineId]. A line on this phone sends straight from its SIM (works offline); a line on another phone
   * goes through the server, which wakes that phone. [pictures], and everything to a group, go out as an MMS. One written
   * before and sent [later] leaves the draft, and what is unread, as they are. [sim]: the SIM card, where the line doesn't say it.
   */
  suspend fun send(context: Context, lineId: Int, address: String, body: String, pictures: List<Uri> = emptyList(), later: Boolean = false, sim: Int? = null) = withContext(Dispatchers.IO) {
    require(canAnswer(address)) { "$address isn't a phone number" }
    val key = addressKey(address)
    if (isOwn(context, lineId)) {
      val subId = SimLines.subIdFor(context, lineId)?.takeIf { it >= 0 } ?: sim ?: answerSim(context, lineId, key)
      sendHere(context, address, body, pictures, subId)
      // Sending means you've read it; the draft is done with.
      if (!later) {
        setState(context, lineId, key, StateRequest(read = true))
        saveDraft(context, lineId, address, "")
      }
    } else {
      val clientId = java.util.UUID.randomUUID().toString()
      val files = MmsPictures.fit(context, pictures, pictures.size * UPLOAD_BYTES, UPLOAD_SIDE)
      val ids = files.map { api(context).uploadPicture(it.data) }
      try {
        api(context).send(lineId, address, body, clientId, ids)
      } catch (e: java.io.IOException) {
        // No connection: it waits (same clientId, so a request that did reach the server isn't sent twice).
        // Only text waits: with pictures it is tried once more, since the answer may be all that was lost.
        Log.w(TAG, "Couldn't reach the server to send", e)
        if (ids.isEmpty()) sendLater(context, lineId, address, body, clientId) else api(context).send(lineId, address, body, clientId, ids)
      }
      if (!later) markLocalRead(context, lineId, key, System.currentTimeMillis())
    }
    notifyChanged()
  }

  /** The SIM card an answer to [key] goes from, where its line doesn't say it; -1: the phone's usual one. */
  fun answerSim(context: Context, lineId: Int, key: String, wroteTo: Int? = null): Int {
    val messages = if (wroteTo != null) emptyList() else ownMessages(context, lineId, key)
    return pickSim(
      SimLines.discover(context).map { it.subId },
      PhoneState.get(context).looks.value[key]?.sim, PrefsStore.current.value.answerSim,
      wroteTo, messages.lastOrNull { it.isIncoming }?.subId, messages.lastOrNull()?.subId,
    )
  }

  /** The SIM card to suggest for a message to [key]: as an answer where they wrote before, else the one for new conversations; null: ask. */
  suspend fun newSim(context: Context, key: String): Int? = withContext(Dispatchers.IO) {
    val sim = if (ownMessages(context, PHONE, key).isNotEmpty()) answerSim(context, PHONE, key)
    else pickSim(SimLines.discover(context).map { it.subId }, PrefsStore.current.value.newSim)
    sim.takeIf { it >= 0 }
  }

  /** The first of [wishes] that is in the phone. [there] is empty where Android doesn't say which are. */
  internal fun pickSim(there: List<Int>, vararg wishes: Int?): Int = wishes.firstOrNull { it != null && it >= 0 && (there.isEmpty() || it in there) } ?: -1

  /** From this phone's SIM [subId]: as an SMS where that is enough. */
  fun sendHere(context: Context, address: String, body: String, pictures: List<Uri>, subId: Int) {
    if (pictures.isEmpty() && groupOf(address) == null) SmsSender.send(context, address, body, subId = subId)
    else MmsSender.send(context, address, body, pictures, subId)
  }

  /** Each picture for another phone, at most: that one makes it as small as its network wants. */
  private const val UPLOAD_BYTES = 1024 * 1024
  private const val UPLOAD_SIDE = 2560

  private val fileLock = Mutex()

  /** A file of a message that the server has, kept here for as long as it is looked at now and then. */
  suspend fun file(context: Context, a: Attachment): Uri = withContext(Dispatchers.IO) {
    if (a.uri != null) return@withContext Uri.parse(a.uri)
    val file = MmsFiles.kept(context, a.id!!)
    fileLock.withLock {
      if (file.exists()) file.setLastModified(System.currentTimeMillis())
      else MmsFiles.new(context, "part").apply { writeBytes(api(context).file(a.id)) }.renameTo(file)
    }
    Uri.fromFile(file)
  }

  /** Sends through a line of another phone as soon as the server can be reached. */
  fun sendLater(context: Context, lineId: Int, address: String, body: String, clientId: String = java.util.UUID.randomUUID().toString()) {
    PhoneState.get(context).changed(lineId, addressKey(address), address, Field.Send, body, System.currentTimeMillis(), clientId)
    tellServer(context, lineId)
  }

  /** The draft of a conversation as the lists have it, for when the server can't be asked. */
  fun knownDraft(lineId: Int, key: String): String? =
    lists.value.values.firstNotNullOfOrNull { l -> l.items.firstOrNull { it.id == conversationId(lineId, key) }?.draft }

  /** An empty [body] removes it. [lineId] null: no line picked yet. */
  suspend fun saveDraft(context: Context, lineId: Int?, address: String, body: String) = withContext(Dispatchers.IO) {
    val phone = PhoneState.get(context)
    val line = lineId ?: PHONE
    val key = addressKey(address)
    val now = System.currentTimeMillis()
    if (line == PHONE && body.isBlank() && phone.draft(key) == null) return@withContext
    if (isOwn(context, line)) phone.setDraft(key, address, body, now)
    phone.changed(line, key, address, Field.Draft, if (line == PHONE) "" else body, now)
    tellServer(context, line)
  }
}

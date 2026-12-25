package app.coco.messenger.cloud

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import app.coco.core.ai.SentTranslations
import app.coco.core.ai.TranslationMemory
import app.coco.core.ai.TranslationPrefs
import app.coco.core.auth.CocoAuth
import app.coco.core.common.InstallationId
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.network.LiveUpdates
import app.coco.core.network.ShownScreens
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.PushRegistrar
import app.coco.core.store.CocoStore
import app.coco.core.ui.SidebarController
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.SMS_APP
import app.coco.messenger.sms.SmsSender
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * The cloud is the source of truth for what the app shows once registered: one inbox across every phone and SIM the
 * signed-in user can read. The last sidebar and lists fetched are kept so the app opens instantly and works offline.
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

  private val _lists = MutableStateFlow<Map<String, ConversationList>>(emptyMap())
  val lists: StateFlow<Map<String, ConversationList>> = _lists.asStateFlow()

  private val _lines = MutableStateFlow<List<Line>>(emptyList())
  val lines: StateFlow<List<Line>> = _lines.asStateFlow()

  /** Something changed (push, local SMS, an action): the screens in sight refetch. */
  private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  val screens = ShownScreens(changed)

  fun notifyChanged() {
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
    // A registration only counts with a Coco Auth session (CocoApp drops a leftover one).
    _registered.value = CloudConfig(context).isRegistered && CocoAuth.account.isSignedIn
    sidebar = SidebarController(SharedPreferencesStore(context, "sidebar"), defaultView = "inbox") { api(context).views() }
    translation = TranslationPrefs(SharedPreferencesStore(context, "translation"))
    translations = TranslationMemory(File(context.noBackupFilesDir, "translations"), max = 2_000)
    sentTranslations = SentTranslations(SharedPreferencesStore(context, "sentTranslations"))
    loadCache(context)
    // The selected view's last copy is read at once, so the first frame of the app already has a list to draw.
    if (_registered.value) (context.applicationContext as app.coco.messenger.CocoApp).scope.launch { showCachedList(context, sidebar.selected.value) }
  }

  /**
   * Called right after Coco Auth sign-in (app "messenger"): registers this phone as a device of the signed-in user,
   * with how to reach it, so notifications work at once. The server knows the phone by [InstallationId], so signing in
   * again updates the same device instead of adding another. If this fails the sign-in is undone (SignInController
   * signs out), so "signed in" always means "registered".
   */
  suspend fun connect(context: Context) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val config = CloudConfig(app)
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
    config.saveRegistration(res.deviceId)
    CocoPush.registered(app, push, res.pushTransports)
    if (push == null) CloudSync.sendPush(app) // no address yet (Google gave none): the worker asks again
    clearCache(app)
    _registered.value = true
    CloudSync.syncNow(app)
    notifyChanged()
  }

  /**
   * Signs this phone out: tells the messenger server (best effort, so its lines show offline right away and nothing
   * waits for this phone), drops queued work and every cached copy, then signs out of Coco Auth.
   */
  suspend fun disconnect(context: Context) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val deviceId = CloudConfig(app).deviceId
    if (deviceId != null && CocoAuth.account.isSignedIn) {
      runCatching { withTimeout(5_000) { api(app).removeDevice(deviceId) } }
        .onFailure { Log.w(TAG, "Couldn't remove this phone on the server", it) }
    }
    forgetRegistration(app)
    CocoAuth.account.signOut()
  }

  /** Local half of [disconnect]; also used when the session ended elsewhere (signed out, revoked, expired). */
  fun forgetRegistration(context: Context) {
    CloudSync.cancelQueued(context)
    CloudConfig(context).clearRegistration()
    CocoPush.signedOut(context)
    clearCache(context)
    sentTranslations.clear()
    translations.clear()
    live = null
    _registered.value = false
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
    sidebar.clear()
    _lists.value = emptyMap()
    _lines.value = emptyList()
  }

  // ---------- Reading ----------

  suspend fun refreshViews(context: Context) = withContext(Dispatchers.IO) {
    // A read still on its way to the server would come back as unread here; the refresh after it lands applies.
    sidebar.refresh(accept = { pendingReads.isEmpty() && hidden.isEmpty() })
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
    showCachedList(context, view)
    val fetched = api(context).conversations(view)
    val list = if (pendingReads.isEmpty() && hidden.isEmpty()) fetched
    else fetched.copy(items = fetched.items.filter { it.id !in hidden }.map { if (it.id in pendingReads) it.copy(unread = 0) else it })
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
      lists + (view to more.copy(items = current.items + more.items.filter { i -> i.id !in seen && i.id !in hidden }))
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

  suspend fun thread(context: Context, lineId: Int, key: String, trash: Boolean = false): ThreadResponse =
    withContext(Dispatchers.IO) {
      api(context).thread(lineId, key, trash).also { if (!trash) ThreadCache.put(context, it) }
    }

  /** Fetches a conversation into the cache (when its notification is posted), so Peek opens instantly. */
  suspend fun prefetchThread(context: Context, lineId: Int, key: String) {
    runCatching { thread(context, lineId, key) }.onFailure { Log.w(TAG, "Prefetch failed", it) }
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
    val local = SmsRepository(context).messagesForKey(key)
      .filter { SimLines.lineFor(context, it.subId) == lineId }
      .map {
        CloudMessage(
          id = "$deviceId:${it.id}",
          date = it.date,
          body = it.body,
          type = it.type,
          fromMe = !it.isIncoming,
          status = when (it.type) {
            1 -> "received"
            2 -> "sent"
            5 -> "failed"
            else -> "sending"
          },
          spam = false,
          trashed = false,
        )
      }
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
    // Local rows are fresher for status (sending -> sent), cloud rows know spam.
    local.forEach { l -> byId[l.id] = byId[l.id]?.let { c -> c.copy(type = l.type, status = l.status) } ?: l }
    val oldest = base.messages.firstOrNull()?.date ?: Long.MIN_VALUE
    val merged = byId.values.filter { cloud == null || it.date >= oldest || !base.hasMore }.sortedBy { it.date }
    return base.copy(messages = merged)
  }

  // ---------- Per-user state ----------

  /** Conversations marked read here whose request hasn't reached the server yet. */
  private val pendingReads: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /**
   * Opening a conversation reads it at once: the list and the drawer counts change on the tap, and the server is told
   * in the background (so backing out right away still counts as read).
   */
  fun markOpened(context: Context, item: ConversationItem) {
    if (item.unread <= 0) return
    val app = context.applicationContext
    applyOptimistic(item.id, item.lineId, StateRequest(read = true))
    pendingReads += item.id
    (app as app.coco.messenger.CocoApp).scope.launch {
      try {
        setState(app, item.lineId, item.addressKey, StateRequest(read = true), optimistic = false)
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't mark read", e)
      } finally {
        pendingReads -= item.id
        runCatching { refreshViews(app) }
      }
    }
  }

  /** Updates the cached lists and the drawer's unread counts as if [state] were already on the server. */
  private fun applyOptimistic(id: String, lineId: Int, state: StateRequest) {
    val before = _lists.value.values.flatMap { it.items }.filter { it.id == id }
    val wasUnread = before.any { it.unread > 0 }
    val starred = before.any { it.starred }
    val archived = before.any { it.archived }
    _lists.update { lists ->
      lists.mapValues { (_, list) ->
        list.copy(items = list.items.map { c ->
          if (c.id != id) c
          else c.copy(
            unread = when (state.read) { true -> 0; false -> maxOf(c.unread, 1); null -> c.unread },
            starred = state.starred ?: c.starred,
            pinned = state.pinned ?: c.pinned,
            archived = state.archived ?: c.archived,
          )
        })
      }
    }
    // Drawer counts are unread conversations: one fewer (or more) in each view the conversation is in.
    val delta = when {
      state.read == true && wasUnread -> -1
      state.read == false && before.isNotEmpty() && !wasUnread -> 1
      else -> 0
    }
    adjustCounts(lineId, starred, archived, delta)
  }

  /** Adds [delta] to the drawer's unread-conversation counts of the views a conversation is in. */
  private fun adjustCounts(lineId: Int, starred: Boolean, archived: Boolean, delta: Int) {
    if (delta == 0) return
    val affected = setOfNotNull("inbox".takeIf { !archived }, "unread", "line:$lineId", "starred".takeIf { starred })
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

  /** A conversation taken out of the lists, and where it stood in each. */
  private class Hidden(val item: ConversationItem, val positions: Map<String, Int>)
  private class PendingSpam(val hidden: List<Hidden>, var job: Job? = null)

  @Volatile private var pendingSpam: PendingSpam? = null

  /** Conversations hidden while their spam waits out the undo window; refreshes keep them hidden. */
  private val hidden: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /**
   * The conversations disappear now, and are really marked spam after [delayMs] unless [undoSpam] is called first. (Spam
   * also removes the SMS from its phone, so it's only sent once it can't be undone.) The next call sends the previous ones
   * right away.
   */
  fun spamWithUndo(context: Context, items: List<ConversationItem>, delayMs: Long = 5_000) {
    val app = context.applicationContext
    commitPendingSpam(app)
    val p = PendingSpam(items.map { item ->
      Hidden(item, _lists.value.mapNotNull { (view, l) -> l.items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }?.let { view to it } }.toMap())
    })
    for (item in items) {
      hidden += item.id
      removeFromLists(item.id)
      adjustCounts(item.lineId, item.starred, item.archived, if (item.unread > 0) -1 else 0)
    }
    pendingSpam = p
    p.job = (app as app.coco.messenger.CocoApp).scope.launch {
      delay(delayMs)
      commit(app, p)
    }
  }

  /** Puts the conversations of the last [spamWithUndo] back where they were, if there is still time. */
  fun undoSpam() {
    val p = pendingSpam ?: return
    p.job?.cancel()
    pendingSpam = null
    p.hidden.sortedBy { it.positions.values.minOrNull() }.forEach(::restore)
  }

  private fun commitPendingSpam(app: Context) {
    val p = pendingSpam ?: return
    p.job?.cancel()
    (app as app.coco.messenger.CocoApp).scope.launch { commit(app, p) }
  }

  private suspend fun commit(app: Context, p: PendingSpam) {
    if (pendingSpam === p) pendingSpam = null
    for (h in p.hidden) {
      try {
        setSpam(app, h.item.lineId, h.item.addressKey, true)
      } catch (e: Exception) {
        Log.w(TAG, "Spam failed", e)
        restore(h)
        _notices.tryEmit("Couldn't mark ${h.item.address} as spam: ${e.message ?: "offline"}")
      } finally {
        hidden -= h.item.id
      }
    }
    runCatching { refreshViews(app) }
  }

  private fun restore(h: Hidden) {
    hidden -= h.item.id
    _lists.update { lists ->
      lists.mapValues { (view, l) ->
        val at = h.positions[view] ?: return@mapValues l
        if (l.items.any { it.id == h.item.id }) l
        else l.copy(items = l.items.toMutableList().apply { add(at.coerceAtMost(size), h.item) })
      }
    }
    adjustCounts(h.item.lineId, h.item.starred, h.item.archived, if (h.item.unread > 0) 1 else 0)
    notifyChanged()
  }

  /** Read/star/archive/pin for this user. Updates the cached lists and counts right away so the UI doesn't wait. */
  suspend fun setState(context: Context, lineId: Int, key: String, state: StateRequest, optimistic: Boolean = true) =
    withContext(Dispatchers.IO) {
      val id = conversationId(lineId, key)
      // Already being marked read by markOpened: don't send it twice.
      if (optimistic && state == StateRequest(read = true) && id in pendingReads) return@withContext
      if (optimistic) applyOptimistic(id, lineId, state)
      try {
        api(context).setState(lineId, key, state)
      } finally {
        notifyChanged()
      }
      if (state.read == true) markLocalRead(context, lineId, key, System.currentTimeMillis())
    }

  /** Reading on any client also clears this phone's notifications and its own SMS database's unread flags. */
  fun markLocalRead(context: Context, lineId: Int, key: String, until: Long) {
    CocoNotifier.cancelThread(context, conversationId(lineId, key), until)
    if (SimLines.subIdFor(context, lineId) == null) return
    val repo = SmsRepository(context)
    val ids = repo.unreadIncoming()
      .filter { addressKey(it.address) == key && it.date <= until && SimLines.lineFor(context, it.subId) == lineId }
      .map { it.id }
    repo.markRead(ids)
  }

  suspend fun setSpam(context: Context, lineId: Int, key: String, spam: Boolean) = withContext(Dispatchers.IO) {
    api(context).setSpam(lineId, key, spam)
    if (spam) {
      removeFromLists(conversationId(lineId, key))
      ThreadCache.forget(context, lineId, key)
    }
    CloudSync.pullChanges(context) // the owning phone (maybe this one) removes it from its SMS store
    notifyChanged()
  }

  suspend fun setTrashed(context: Context, lineId: Int, key: String, trashed: Boolean) = withContext(Dispatchers.IO) {
    api(context).setTrashed(lineId, key, trashed)
    removeFromLists(conversationId(lineId, key))
    if (trashed) ThreadCache.forget(context, lineId, key)
    CloudSync.pullChanges(context)
    notifyChanged()
  }

  private fun removeFromLists(id: String) {
    _lists.update { lists -> lists.mapValues { (_, l) -> l.copy(items = l.items.filter { it.id != id }) } }
  }

  // ---------- Sending ----------

  /**
   * Sends through [lineId]. A line on this phone sends straight from its SIM (works offline); a line on another phone
   * goes through the server, which wakes that phone.
   */
  suspend fun send(context: Context, lineId: Int, address: String, body: String) = withContext(Dispatchers.IO) {
    require(canReceive(address)) { "$address isn't a phone number" }
    val subId = SimLines.subIdFor(context, lineId)
    if (subId != null) {
      SmsSender.send(context, address, body, subId = subId)
      val key = addressKey(address)
      // Sending means you've read it; also drop any draft (best effort, offline is fine).
      runCatching {
        api(context).setState(lineId, key, StateRequest(read = true))
        api(context).saveDraft(lineId, address, "")
      }.onFailure { Log.w(TAG, "Couldn't update state after local send", it) }
      markLocalRead(context, lineId, key, System.currentTimeMillis())
    } else {
      val clientId = java.util.UUID.randomUUID().toString()
      try {
        api(context).send(lineId, address, body, clientId)
      } catch (e: java.io.IOException) {
        // No connection: queue it (same clientId, so a request that did reach the server isn't sent twice).
        Log.w(TAG, "Send queued until online", e)
        CloudSync.cloudSend(context, lineId, address, body, clientId)
      }
      markLocalRead(context, lineId, addressKey(address), System.currentTimeMillis())
    }
    notifyChanged()
  }

  suspend fun saveDraft(context: Context, lineId: Int?, address: String, body: String) = withContext(Dispatchers.IO) {
    api(context).saveDraft(lineId, address, body)
    notifyChanged()
  }
}

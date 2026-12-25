package app.coco.messenger.cloud

import android.content.Context
import android.util.Log
import app.coco.core.items.CocoItem
import app.coco.core.items.CocoQuery
import app.coco.core.items.ItemText
import app.coco.core.items.matchesIn
import app.coco.core.search.CocoSearch
import app.coco.core.search.SearchTier
import app.coco.core.search.SearchTiers
import app.coco.core.search.Tier
import app.coco.core.search.TierPage
import app.coco.core.store.CocoStore
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.SMS_APP
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Message search on the shared tier ladder (core:search): `device` (the cached conversations in core:store plus this
 * phone's own SMS store) at every keystroke, then the server's `index` while typing, page by page. Results never move;
 * editing the query keeps those that still match. Server hits are kept on the phone.
 */
fun messageSearch(context: Context, scope: CoroutineScope, remote: Boolean): CocoSearch {
  // Without an account only this phone's SMS: what an ended session left in the store can't be opened.
  if (!remote) return CocoSearch(scope, listOf(SearchTier(Tier.Device, auto = true, delayMs = 0, errorMessage = "Couldn't search this phone") { r ->
    TierPage(PhoneSmsIndex.search(context, r.query, r.container))
  }))
  val store = CocoStore.get(context)
  val device = SearchTiers.device(store, SMS_APP, extra = { q, container -> PhoneSmsIndex.search(context, q, container) })
  val tiers = listOf(device, SearchTiers.index(Cloud.api(context).search, store, errorMessage = "Can't reach the server: showing this phone's messages only"))
  return CocoSearch(scope, tiers)
}

/** One SMS of this phone's own database as the shared item: the same id, thread and data as its notification. */
fun phoneSmsItem(m: SmsMessage, deviceId: String?, lineId: Int, lineName: String): CocoItem {
  val key = addressKey(m.address)
  return CocoItem(
    app = SMS_APP,
    id = "${deviceId ?: "local"}:${m.id}",
    container = if (lineId != PHONE) lineId.toString() else "",
    containerName = lineName,
    thread = conversationId(lineId, key),
    date = m.date,
    title = m.address,
    who = m.address,
    snippet = m.body,
    unread = m.isIncoming && !m.read,
    fromMe = !m.isIncoming,
    data = buildJsonObject {
      put("lineId", lineId)
      put("addressKey", key)
      put("address", m.address)
      put("localId", m.id)
      put("subId", m.subId)
      if (deviceId != null) put("deviceId", deviceId)
    },
  )
}

/**
 * The phone's own SMS store as the device tier's extra local source: every SMS folded once and kept in memory, so a
 * query is a scan of ready-made strings (a few milliseconds even for tens of thousands of messages).
 */
object PhoneSmsIndex {
  private const val TAG = "CocoSearch"

  private class Entry(val item: CocoItem, val text: String)

  @Volatile private var entries: List<Entry>? = null
  @Volatile private var loading: CompletableDeferred<List<Entry>>? = null

  /** (Re)builds the index in the background; searches use the previous one until it's ready. */
  suspend fun refresh(context: Context) {
    build(context)
  }

  private suspend fun build(context: Context): List<Entry> {
    loading?.let { if (it.isActive) return it.await() }
    val d = CompletableDeferred<List<Entry>>()
    loading = d
    val built = withContext(Dispatchers.IO) {
      runCatching { read(context) }.onFailure { Log.w(TAG, "Couldn't index SMS", it) }.getOrDefault(entries.orEmpty())
    }
    entries = built
    d.complete(built)
    return built
  }

  private fun read(context: Context): List<Entry> {
    val config = CloudConfig(context)
    val registered = config.isRegistered
    val deviceId = config.deviceId.takeIf { registered }
    val names = Cloud.lines.value.associate { it.id to it.name }
    val lineOf = HashMap<Int, Int>()
    val hidden = PhoneState.get(context).hidden() // spam and trash aren't found
    return SmsRepository(context).all().filter { m -> hidden[m.id]?.date != m.date }.map { m ->
      val lineId = if (registered) lineOf.getOrPut(m.subId) { SimLines.lineFor(context, m.subId) ?: PHONE } else PHONE
      val item = phoneSmsItem(m, deviceId, lineId, names[lineId].orEmpty())
      Entry(item, ItemText.haystack(item))
    }
  }

  /** Matches, newest first, on line [container] only if given. Waits for the first build if there's none yet. */
  suspend fun search(context: Context, query: CocoQuery, container: String? = null, limit: Int = 300): List<CocoItem> {
    val all = entries ?: build(context)
    return withContext(Dispatchers.Default) {
      all.asSequence().filter { query.matchesIn(container, it.item, it.text) }
        .map { it.item }.take(limit).toList()
    }
  }

  /** The numbers and names this phone's SMS came from, newest first. */
  suspend fun senders(context: Context): List<String> =
    (entries ?: build(context)).asSequence().filter { !it.item.fromMe }.map { it.item.who }.distinct().toList()
}

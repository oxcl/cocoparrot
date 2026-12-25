package app.coco.core.search

import app.coco.core.items.CocoItem
import app.coco.core.items.CocoQuery
import app.coco.core.items.ItemText
import app.coco.core.items.SearchResponse
import app.coco.core.items.TextFold
import app.coco.core.items.matchesIn
import app.coco.core.store.CocoStore
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** The rungs of the search ladder, cheapest first (docs/SHARED.md §3). [wire] is the name in the HTTP contract. */
enum class Tier(val wire: String) { Device("device"), Index("index"), Upstream("upstream") }

/**
 * What a tier is asked: the query as written (typed text plus the chips' words), the same parsed, the cursor of its
 * next page (null = first) and the line or account to stay in (null = all).
 */
data class SearchRequest(val raw: String, val query: CocoQuery, val cursor: String? = null, val container: String? = null)

/**
 * One tier's answer. [texts] may give, by [CocoItem.key], the folded text an item was matched on when it holds more
 * than the item itself (a cached full body), so an edited query re-checks it on that.
 */
data class TierPage(val items: List<CocoItem>, val next: String? = null, val texts: Map<String, String> = emptyMap())

/**
 * One rung: runs while typing ([auto], after [delayMs] without a keystroke) or only on the keyboard's search key, and
 * may page with a cursor. Built by [SearchTiers]; [errorMessage] is shown when it fails (the results so far stay).
 */
class SearchTier(
  val tier: Tier,
  val auto: Boolean,
  val delayMs: Long,
  val errorMessage: String,
  val fetch: suspend (SearchRequest) -> TierPage,
)

/**
 * The one HTTP search client of every product (docs/SHARED.md §3):
 * `GET <base>/<path>?q&tier&cursor&limit&container` → [SearchResponse]. [http] is the app's core:network client
 * (auth, errors); [path] is relative to its base (mail "api/search", messenger "v1/search").
 */
class SearchClient(private val http: HttpClient, private val path: String, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
  suspend fun search(q: String, tier: Tier, cursor: String? = null, limit: Int = 30, container: String? = null): SearchResponse =
    http.get(path) {
      parameter("q", q)
      parameter("tier", tier.wire)
      parameter("tz", zone().wireName())
      cursor?.let { parameter("cursor", it) }
      parameter("limit", limit)
      container?.let { parameter("container", it) }
    }.body()
}

/** Builds the standard tiers. An app picks the ones it has and plugs in its data sources. */
object SearchTiers {
  /**
   * `device`: every keystroke, instant. Cached items of [app] in [store] plus the app's own [extra] local source (e.g.
   * the phone's SMS store), merged newest first.
   */
  fun device(
    store: CocoStore,
    app: String,
    limit: Int = 300,
    extra: (suspend (CocoQuery, container: String?) -> List<CocoItem>)? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
  ) = SearchTier(Tier.Device, auto = true, delayMs = 0, errorMessage = "Couldn't search this phone") { r ->
    val stored = withContext(io) { store.search(app, r.query, limit, r.container) }
    val own = extra?.invoke(r.query, r.container).orEmpty()
    val items = (stored.map { it.item } + own).sortedByDescending { it.date }.distinctBy { it.key }.take(limit)
    TierPage(items, texts = stored.associate { it.item.key to it.text })
  }

  /** `index`: the product server's own database, while typing (after [delayMs]), paged. Hits go into [store]. */
  fun index(
    client: SearchClient,
    store: CocoStore?,
    delayMs: Long = 250,
    errorMessage: String = "Can't reach the server: showing what's on this phone",
    io: CoroutineDispatcher = Dispatchers.IO,
  ) = SearchTier(Tier.Index, auto = true, delayMs = delayMs, errorMessage = errorMessage) { r ->
    remote(client, store, Tier.Index, r, io)
  }

  /** `upstream`: the provider, through the product server, on the keyboard's search key. Hits go into [store]. */
  fun upstream(
    client: SearchClient,
    store: CocoStore?,
    errorMessage: String = "Couldn't search your providers",
    io: CoroutineDispatcher = Dispatchers.IO,
  ) = SearchTier(Tier.Upstream, auto = false, delayMs = 0, errorMessage = errorMessage) { r ->
    remote(client, store, Tier.Upstream, r.copy(cursor = null), io)
  }

  private suspend fun remote(client: SearchClient, store: CocoStore?, tier: Tier, r: SearchRequest, io: CoroutineDispatcher): TierPage =
    withContext(io) {
      val res = client.search(r.raw.trim(), tier, r.cursor, container = r.container)
      // Whatever was found once is found offline next time (a full cache never fails the search).
      if (store != null) runCatching { store.put(res.items) }
      TierPage(res.items, res.next.takeIf { tier != Tier.Upstream })
    }
}

/**
 * Search, the same in every app (docs/SHARED.md §3): one ladder of [tiers], cheapest first. Results only ever append
 * (never reorder), duplicates (same [CocoItem.key]) are dropped, and editing the query keeps the results that still
 * match, re-checked with the shared folding ([CocoQuery.matches]). [extraKeys] are the app's own `key:value` filters
 * (mail: tier, account).
 */
class CocoSearch(
  scope: CoroutineScope,
  tiers: List<SearchTier>,
  private val extraKeys: Collection<String> = emptyList(),
) {
  private val texts = ConcurrentHashMap<String, String>()
  @Volatile private var parsed: Pair<String, CocoQuery> = "" to CocoQuery()
  @Volatile private var container: String? = null

  /** [raw] parsed once per distinct text (every keystroke compares and re-checks results with it). */
  fun parse(raw: String): CocoQuery {
    val p = parsed
    if (p.first == raw) return p.second
    return CocoQuery.parse(raw, extraKeys).also { parsed = raw to it }
  }

  private val engine = AppendOnlySearch(
    scope = scope,
    passes = tiers.map { t ->
      SearchPass<CocoItem>(t.tier.wire, auto = t.auto, delayMs = t.delayMs, errorMessage = t.errorMessage) { raw, cursor ->
        val page = t.fetch(SearchRequest(raw, parse(raw), cursor, container))
        texts.putAll(page.texts)
        SearchPage(page.items, page.next)
      }
    },
    key = { it.key },
    normalize = { key(it, container) },
    stillMatches = { raw, item ->
      parse(raw).matchesIn(container, item, texts[item.key] ?: ItemText.haystack(item))
    },
  )

  /** [SearchState.running] is the [Tier.wire] name of the tier fetching. */
  val state: StateFlow<SearchState<CocoItem>> = engine.state

  /** The current query, parsed. */
  val query: CocoQuery get() = parse(state.value.query)

  /** What two queries are compared by: an edit that parses the same changes nothing. */
  fun key(raw: String, container: String? = null): Pair<CocoQuery, String?> = parse(raw) to container

  /** A [container] (line or account) is searched even with no query: everything in it, newest first. */
  fun onQuery(raw: String, container: String? = null) {
    this.container = container
    engine.onQuery(raw, always = container != null)
  }

  /** The keyboard's search key: also the tiers that only run then (upstream). */
  fun submit() = engine.submit()

  fun loadMore() = engine.loadMore()

  fun clear() {
    container = null
    engine.clear()
    texts.clear()
  }

  /** Where the query's words occur in [text] (ranges of the original text), for highlighting a result. */
  fun highlights(text: String, query: CocoQuery = this.query): List<IntRange> = TextFold.highlights(text, query.words)
}

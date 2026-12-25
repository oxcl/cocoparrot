package app.coco.core.search

import app.coco.core.items.CocoItem
import app.coco.core.items.SearchResponse
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.core.store.ItemBody
import app.coco.core.store.JdbcSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CocoSearchTest {
  private val db = JdbcSqlDb()
  private val store = CocoStore(db)
  private val requests = mutableListOf<Url>()
  /** tier → pages the fake server answers, in order. */
  private val answers = mutableMapOf<String, ArrayDeque<SearchResponse>>()
  private var failing = false

  /** The fake server, on the test's scheduler so virtual time drives it too. */
  private fun client(io: CoroutineDispatcher): SearchClient {
    val engine = MockEngine(
      MockEngineConfig().apply {
        dispatcher = io
        addHandler { req ->
          requests += req.url
          if (failing) return@addHandler respond("{\"error\":\"down\"}", HttpStatusCode.ServiceUnavailable)
          val tier = req.url.parameters["tier"]!!
          val page = answers[tier]?.removeFirstOrNull() ?: SearchResponse(tier = tier)
          respond(CocoJson.encodeToString(SearchResponse.serializer(), page), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
      },
    )
    return SearchClient(CocoHttp.client("https://mail.test/", engine), "api/search")
  }

  @After fun close() = db.close()

  private fun item(id: String, date: Long, title: String, snippet: String = "") =
    CocoItem(app = "mail", id = id, container = "1", containerName = "me@x.com", thread = "t$id", date = date, title = title, who = "Bob <bob@x.com>", snippet = snippet)

  private fun answer(tier: String, vararg pages: SearchResponse) { answers[tier] = ArrayDeque(pages.toList()) }

  @Test fun deviceFirst_thenIndexPaged_thenUpstreamOnSubmit_allAppended_withoutDuplicates() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    store.put(listOf(item("1:a", 10, "Invoice March"), item("1:b", 5, "Lunch")))
    answer("index", SearchResponse("invoice", "index", listOf(item("1:a", 10, "Invoice March"), item("1:c", 8, "Invoice Feb")), next = "c2"), SearchResponse(items = listOf(item("1:d", 2, "Invoice Jan"))))
    answer("upstream", SearchResponse(items = listOf(item("1:e", 1, "Old invoice"), item("1:c", 8, "Invoice Feb")), next = "ignored"))
    val search = CocoSearch(
      this,
      listOf(SearchTiers.device(store, "mail", io = io), SearchTiers.index(client(io), store, io = io), SearchTiers.upstream(client(io), store, io = io)),
      extraKeys = listOf("tier", "account"),
    )

    search.onQuery("invoice")
    runCurrent()
    assertEquals(listOf("1:a"), search.state.value.results.map { it.id })
    advanceTimeBy(300)
    runCurrent()
    assertEquals(listOf("1:a", "1:c"), search.state.value.results.map { it.id })
    search.loadMore()
    advanceUntilIdle()
    assertEquals(listOf("1:a", "1:c", "1:d"), search.state.value.results.map { it.id })
    assertTrue("only upstream is left, and it waits for the search key", !search.state.value.done)

    search.submit()
    advanceUntilIdle()
    assertEquals(listOf("1:a", "1:c", "1:d", "1:e"), search.state.value.results.map { it.id })
    assertTrue(search.state.value.done)

    assertEquals(listOf("index", "index", "upstream"), requests.map { it.parameters["tier"] })
    assertEquals(listOf(null, "c2", null), requests.map { it.parameters["cursor"] })
    assertEquals("/api/search", requests[0].encodedPath)
    assertEquals("invoice", requests[0].parameters["q"])
    assertEquals("30", requests[0].parameters["limit"])
    assertNull(requests[0].parameters["container"])
    // every server hit was written into the store: found offline next time
    assertEquals(listOf("1:a", "1:c", "1:d", "1:e"), store.search("mail", search.parse("invoice")).map { it.item.id })
  }

  @Test fun editingTheQuery_keepsWhatStillMatches_includingByCachedBody() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    store.put(item("1:a", 10, "Hello"), ItemBody("the quarterly report is attached"))
    store.put(listOf(item("1:b", 9, "Report draft")))
    val search = CocoSearch(this, listOf(SearchTiers.device(store, "mail", io = io)))
    search.onQuery("report")
    advanceUntilIdle()
    assertEquals(listOf("1:a", "1:b"), search.state.value.results.map { it.id })
    search.onQuery("report quarterly")
    runCurrent()
    // 1:a matched on its body, which only the store knows: it stays in place
    assertEquals(listOf("1:a"), search.state.value.results.map { it.id })
    assertEquals(listOf(4..12), search.highlights("the quarterly report").take(1))
    assertEquals(listOf("report", "quarterly"), search.query.terms)
  }

  @Test fun theAppsOwnLocalSource_isMergedIntoTheDeviceTier() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    store.put(listOf(item("1:a", 10, "Pizza tonight")))
    val phone = listOf(item("1:a", 10, "Pizza tonight"), item("p:1", 20, "pizza?"), item("p:2", 30, "no"))
    val search = CocoSearch(this, listOf(SearchTiers.device(store, "mail", io = io, extra = { q, _ -> phone.filter { it.title.lowercase().contains(q.terms.first()) } })))
    search.onQuery("pizza")
    advanceUntilIdle()
    assertEquals(listOf("p:1", "1:a"), search.state.value.results.map { it.id })
  }

  @Test fun aServerFailure_keepsTheDeviceResults_andSaysSo() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    failing = true
    store.put(listOf(item("1:a", 10, "Invoice")))
    val search = CocoSearch(this, listOf(SearchTiers.device(store, "mail", io = io), SearchTiers.index(client(io), store, errorMessage = "Offline", io = io)))
    search.onQuery("invoice")
    advanceUntilIdle()
    assertEquals(listOf("1:a"), search.state.value.results.map { it.id })
    assertEquals("Offline", search.state.value.error)
  }

  @Test fun `settled once the automatic tiers are done, and again after the search key`() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    val client = client(io)
    val search = CocoSearch(this, listOf(SearchTiers.index(client, store, io = io), SearchTiers.upstream(client, store, io = io)))
    search.onQuery("flight")
    runCurrent()
    assertEquals(false, search.state.value.settled)
    advanceUntilIdle()
    assertTrue(search.state.value.settled)
    assertEquals(false, search.state.value.done)
    search.submit()
    assertEquals(false, search.state.value.settled)
    advanceUntilIdle()
    assertTrue(search.state.value.settled && search.state.value.done)
  }

  @Test fun `the container narrows every tier and dropping it searches again`() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    store.put(listOf(item("1", 1, "flight one"), item("2", 2, "flight two").copy(container = "2")))
    val search = CocoSearch(this, listOf(SearchTiers.device(store, "mail", io = io), SearchTiers.index(client(io), store, delayMs = 0, io = io)))
    search.onQuery("flight", "2")
    advanceUntilIdle()
    assertEquals(listOf("2"), search.state.value.results.map { it.id })
    assertEquals("2", requests.last().parameters["container"])
    assertTrue(requests.last().parameters["tz"]!!.isNotEmpty())
    search.onQuery("flight")
    advanceUntilIdle()
    assertEquals(listOf("2", "1"), search.state.value.results.map { it.id })
    assertNull(requests.last().parameters["container"])
  }

  @Test fun `a line or account chosen with no words lists what is in it, and clearing ends that`() = runTest {
    val io = StandardTestDispatcher(testScheduler)
    store.put(listOf(item("1", 1, "one"), item("2", 2, "two").copy(container = "2"), item("3", 3, "three").copy(container = "2")))
    val search = CocoSearch(this, listOf(SearchTiers.device(store, "mail", io = io), SearchTiers.index(client(io), store, delayMs = 0, io = io)))
    search.onQuery("", "2")
    advanceUntilIdle()
    assertTrue(search.state.value.active && search.state.value.settled)
    assertEquals(listOf("3", "2"), search.state.value.results.map { it.id })
    assertEquals("", requests.single().parameters["q"])
    assertEquals("2", requests.single().parameters["container"])

    // Words typed and erased again: what stays in the account stays on screen.
    search.onQuery("three", "2")
    advanceUntilIdle()
    assertEquals(listOf("3"), search.state.value.results.map { it.id })
    search.onQuery("", "2")
    advanceUntilIdle()
    assertEquals(listOf("3", "2"), search.state.value.results.map { it.id })

    search.clear()
    advanceUntilIdle()
    assertTrue(!search.state.value.active && search.state.value.results.isEmpty())
  }
}

package app.coco.jobs.data

import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlRepositoryTest {
  private val server = FakeServer().apply {
    history = (9L downTo 1L).map { Activity(it, 1_766_000_000_000 + it, "owner", "job.status", if (it % 2 == 0L) "skipped" else "other", "Row $it", canUndo = true) }
  }
  private val store = CocoStore(JdbcSqlDb())
  private fun repo() = ControlRepository(SeenStore(store), EmptyCoroutineContext) { server.api }
  private fun Feed.ids() = state.value!!.activity.map { it.id }

  @Test fun historyComesInPagesAndIsNarrowed() = runBlocking {
    server.pageSize = 3
    val feed = repo().feed()
    feed.refresh()
    feed.more()
    assertEquals(listOf(9L, 8, 7, 6, 5, 4), feed.ids())
    feed.refresh()
    assertEquals("a refresh keeps what was scrolled to", 6, feed.ids().size)
    feed.more()
    feed.more()
    assertEquals((9L downTo 1L).toList(), feed.ids())
    val skipped = repo().feed("skipped")
    skipped.refresh()
    assertEquals(listOf(8L, 6, 4), skipped.ids())
  }

  @Test fun oneRowIsFoundByItsNumber() = runBlocking {
    val repo = repo()
    repo.refreshRow(4)
    assertEquals("Row 4", repo.rows.value[4]?.summary)
    server.history = server.history.filter { it.id != 4L }
    assertEquals("It isn't in the history", failure { repo.refreshRow(4) })
  }

  @Test fun onlyTheChangedListOfTheSearchIsSent() = runBlocking {
    server.search = Search(listOf(IT_REMOTE), avoid = listOf("Ads"))
    val repo = repo()
    repo.refreshSearch()
    val change = repo.saveSearchLists(JsonObject(mapOf("avoid" to JsonArray(listOf(JsonPrimitive("Gambling"))))))
    assertEquals("""{"avoid":["Gambling"]}""", server.sent)
    assertEquals(Search(listOf(IT_REMOTE), avoid = listOf("Gambling")), repo.search.value)
    assertEquals(listOf(1L), change.activity)
    server.offline = true
    val later = repo()
    assertThrows(IOException::class.java) { runBlocking { later.refreshSearch() } }
    assertEquals(listOf(IT_REMOTE), later.search.value?.searches)
  }

  @Test fun aSearchIsSwitchedAtOnceAndPutBackWhenTheServerRefuses() = runBlocking {
    server.search = Search(listOf(IT_REMOTE))
    val repo = repo()
    repo.refreshSearch()
    fun on() = repo.search.value!!.searches.single().enabled
    server.onChange = { assertFalse(on()) }
    repo.switchSearch(IT_REMOTE.id, false)
    assertEquals("""{"enabled":false}""", server.sent)
    server.onChange = {}
    server.refusal = "Not now"
    assertEquals("Not now", failure { repo.switchSearch(IT_REMOTE.id, true) })
    assertFalse(on())
  }

  @Test fun aSearchIsSavedWholeSoThatThePayCanGo() = runBlocking {
    server.search = Search(listOf(IT_REMOTE.copy(pay = Pay(50.0, "EUR", "hour"))))
    val repo = repo()
    repo.refreshSearch()
    repo.saveSearch(IT_REMOTE, isNew = false)
    assertTrue(server.sent, server.sent.contains("\"pay\":null") && !server.sent.contains("\"id\""))
    assertEquals(listOf(IT_REMOTE), server.search.searches)
    server.loseNextAnswer = true
    val other = IT_REMOTE.copy(id = "s2")
    assertNotNull(failure { repo.saveSearch(other, isNew = true) })
    repo.saveSearch(other, isNew = true)
    assertEquals(listOf(IT_REMOTE, other), repo.search.value!!.searches)
    repo.deleteSearch("s2")
    assertEquals(listOf(IT_REMOTE), repo.search.value!!.searches)
  }

  @Test fun anAgentsKeyIsHeldOnlyUntilItIsTakenAndNeverWrittenDown() = runBlocking {
    val repo = repo()
    repo.addAgent(AgentChange("Searcher", listOf("jobs")))
    val key = repo.newKey.value!!.key
    assertEquals("Searcher", repo.agents.value!!.agents.single().name)
    listOf("agents", "search", "settings", "phones", "activity").forEach { assertFalse(store.value("jobs", it).orEmpty().contains(key)) }
    repo.forgetKey()
    assertNull(repo.newKey.value)
    repo.saveAgent("a1", AgentChange("Finder", listOf("search", "work")))
    assertEquals("Finder", repo.agents.value!!.agents.single().name)
    repo.revokeAgent("a1")
    assertNotNull(repo.agents.value!!.agents.single().revokedAt)
  }
}

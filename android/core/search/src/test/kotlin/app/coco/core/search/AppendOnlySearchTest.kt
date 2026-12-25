package app.coco.core.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppendOnlySearchTest {
  private data class Hit(val id: String, val text: String)

  private val local = listOf(Hit("1", "apple pie"), Hit("2", "apple juice"), Hit("3", "banana"))
  private val remote = listOf(Hit("2", "apple juice"), Hit("4", "apple tart"), Hit("5", "apple cider"), Hit("6", "apple jam"))

  private fun matches(q: String, h: Hit) = q.trim().split(" ").all { h.text.contains(it) }

  @Test fun localFirst_thenServerAppended_withoutDuplicates_orReordering() = runTest {
    val serverCalls = mutableListOf<String?>()
    val search = AppendOnlySearch(
      scope = this,
      passes = listOf(
        SearchPass("local") { q, _ -> SearchPage(local.filter { matches(q, it) }) },
        SearchPass("server", delayMs = 250) { q, cursor ->
          serverCalls += cursor
          val all = remote.filter { matches(q, it) }
          if (cursor == null) SearchPage(all.take(2), next = "p2") else SearchPage(all.drop(2))
        },
      ),
      key = { it.id },
      stillMatches = ::matches,
    )
    search.onQuery("apple")
    runCurrent()
    assertEquals(listOf("1", "2"), search.state.value.results.map { it.id }) // local, instantly
    advanceTimeBy(300)
    // server page 1: "2" is a duplicate, "4" is appended after the local ones
    assertEquals(listOf("1", "2", "4"), search.state.value.results.map { it.id })
    assertFalse(search.state.value.done)
    search.loadMore()
    advanceUntilIdle()
    assertEquals(listOf("1", "2", "4", "5", "6"), search.state.value.results.map { it.id })
    assertTrue(search.state.value.done)
    assertEquals(listOf(null, "p2"), serverCalls)
  }

  @Test fun editingTheQuery_keepsWhatStillMatchesInPlace() = runTest {
    val search = AppendOnlySearch(
      scope = this,
      passes = listOf(SearchPass<Hit>("local") { q, _ -> SearchPage((local + remote).filter { matches(q, it) }) }),
      key = { it.id },
      stillMatches = ::matches,
    )
    search.onQuery("apple")
    advanceUntilIdle()
    assertEquals(listOf("1", "2", "4", "5", "6"), search.state.value.results.map { it.id })
    search.onQuery("apple j")
    runCurrent()
    // "apple juice" and "apple jam" keep their places; nothing new jumps ahead of them.
    assertEquals(listOf("2", "6"), search.state.value.results.map { it.id })
  }

  @Test fun withoutStillMatches_anEditStartsOver_andNormalizedEditsDoNothing() = runTest {
    var calls = 0
    val search = AppendOnlySearch(
      scope = this,
      passes = listOf(SearchPass<Hit>("local") { q, _ -> calls++; SearchPage(local.filter { matches(q, it) }) }),
      key = { it.id },
    )
    search.onQuery("apple")
    advanceUntilIdle()
    search.onQuery("apple ") // same after trim: no new search
    advanceUntilIdle()
    assertEquals(1, calls)
    assertEquals("apple ", search.state.value.query)
    search.onQuery("banana")
    runCurrent()
    assertEquals(listOf("3"), search.state.value.results.map { it.id })
    search.clear()
    assertFalse(search.state.value.active)
    assertTrue(search.state.value.results.isEmpty())
  }

  @Test fun submitOnlyPasses_runAfterTheAutomaticOnes_andOnlyOnce() = runTest {
    var providerRuns = 0
    val search = AppendOnlySearch(
      scope = this,
      passes = listOf(
        SearchPass<Hit>("index", delayMs = 250) { _, _ -> SearchPage(listOf(local[0])) },
        SearchPass("provider", auto = false) { _, _ -> providerRuns++; SearchPage(listOf(remote[1], local[0])) },
      ),
      key = { it.id },
    )
    search.onQuery("apple")
    advanceUntilIdle()
    assertFalse("a pass waiting for submit keeps it from being done", search.state.value.done)
    search.submit()
    search.submit()
    advanceUntilIdle()
    assertEquals(1, providerRuns)
    assertEquals(listOf("1", "4"), search.state.value.results.map { it.id })
    assertTrue(search.state.value.done)
  }

  @Test fun aFailingPass_keepsEarlierResults_andShowsItsMessage() = runTest {
    val search = AppendOnlySearch(
      scope = this,
      passes = listOf(
        SearchPass<Hit>("local") { _, _ -> SearchPage(listOf(local[0])) },
        SearchPass("server", errorMessage = "Offline: this phone only") { _, _ -> throw java.io.IOException("down") },
      ),
      key = { it.id },
    )
    search.onQuery("apple")
    advanceUntilIdle()
    assertEquals(listOf("1"), search.state.value.results.map { it.id })
    assertEquals("Offline: this phone only", search.state.value.error)
    assertNull(search.state.value.running)
  }
}

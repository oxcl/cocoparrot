package app.coco.jobs.data

import app.coco.core.network.ApiException
import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsRepositoryTest {
  private val server = FakeServer().apply { listOf(MAPS, SENT, LINK_ONLY).forEach { jobs[it.id] = it } }
  private val store = CocoStore(JdbcSqlDb())

  /** The quiet refresh after a change is left out (its scope is over), so each test sees only what it asks for. */
  private fun data() = ServerData(SeenStore(store), CoroutineScope(SupervisorJob().apply { cancel() }), EmptyCoroutineContext) { server.api }
  private fun JobsRepository.shown() = list.value.jobs.map { it.id }

  @Test fun theListIsNarrowedAndCounted() = runBlocking {
    val repo = data().jobs
    repo.show(FILTER_ACTIVE)
    assertEquals(listOf("j3", "j1"), repo.shown())
    assertEquals(mapOf("running" to 1, "collected" to 2, "active" to 2, "submitted" to 1, "skipped" to 0, "closed" to 0), repo.list.value.counts)
    repo.show(FILTER_SUBMITTED, "bank")
    assertEquals(listOf("j2"), repo.shown())
    assertEquals(0, repo.list.value.counts["active"])
  }

  @Test fun pagesAreAddedAndARefreshKeepsThemAll() = runBlocking {
    server.pageSize = 2
    (10..14).forEach { server.jobs["j$it"] = MAPS.copy(id = "j$it") }
    val repo = data().jobs
    repo.show(FILTER_ACTIVE)
    assertEquals(2, repo.shown().size)
    repo.more()
    repo.more()
    assertEquals(6, repo.shown().size)
    server.jobs["j15"] = MAPS.copy(id = "j15")
    repo.refresh()
    assertEquals(listOf("j15", "j14", "j13", "j12", "j11", "j10"), repo.shown())
    repo.more()
    assertEquals(8, repo.shown().size)
    assertNull(repo.list.value.next)
  }

  @Test fun whatWasSeenIsThereOfflineAndCanBeSearched() = runBlocking {
    data().jobs.run { show(FILTER_ACTIVE); refreshJob("j1") }
    server.offline = true
    val later = data().jobs
    assertThrows(IOException::class.java) { runBlocking { later.show(FILTER_ACTIVE) } }
    assertEquals(listOf("j3", "j1"), later.shown())
    assertThrows(IOException::class.java) { runBlocking { later.show(FILTER_ACTIVE, "MAPS kotlin") } }
    assertEquals(listOf("j1"), later.shown())
    assertFalse(later.list.value.loaded)
    assertThrows(IOException::class.java) { runBlocking { later.refreshJob("j1") } }
    assertEquals("We make maps.\n\nYou write Kotlin.", later.details.value["j1"]?.posting)
  }

  @Test fun aSkippedJobLeavesTheListAndComesBackWithUndo() = runBlocking {
    val data = data()
    data.jobs.show(FILTER_ACTIVE)
    data.jobs.refreshJob("j1")
    val change = data.jobs.setStatus(listOf("j1"), SKIPPED, " too far ")
    assertEquals("""{"ids":["j1"],"status":"skipped","reason":"too far"}""", server.sent)
    assertEquals(listOf("j3"), data.jobs.shown())
    assertEquals(1, data.jobs.list.value.counts["skipped"])
    assertEquals("too far", data.jobs.details.value["j1"]?.statusReason)
    server.jobs["j1"] = MAPS // what the undo does on the server
    data.undo(change)
    assertEquals(change.activity, server.undone)
    assertEquals(setOf("j1", "j3"), data.jobs.shown().toSet())
    assertEquals(FOUND, data.jobs.details.value["j1"]?.status)
  }

  @Test fun aRefusedChangeChangesNothingHere() = runBlocking {
    val repo = data().jobs.apply { show(FILTER_ACTIVE) }
    server.refusal = "It has no CV"
    val e = assertThrows(ApiException::class.java) { runBlocking { repo.setStatus(listOf("j1"), READY) } }
    assertEquals("It has no CV", e.message)
    assertEquals(listOf("j3", "j1"), repo.shown())
  }

  @Test fun aRefusedUndoSaysWhy() = runBlocking {
    val data = data()
    val change = data.jobs.setStatus(listOf("j1"), SKIPPED)
    server.refusal = "Changed since then"
    assertEquals("Changed since then", failure { data.undo(change) })
  }

  @Test fun submittingIsShownAtOnce() = runBlocking {
    val repo = data().jobs.apply { refreshJob("j1") }
    repo.submitted("j1")
    assertEquals(SUBMITTED, repo.details.value["j1"]?.status)
    assertTrue("POST jobs/j1/submitted" in server.calls)
  }

  @Test fun aJobIsAddedOnceHoweverOftenItIsSent() = runBlocking {
    val repo = data().jobs
    val new = NewJob("n1", url = "https://example.net/job")
    server.loseNextAnswer = true
    assertThrows(IOException::class.java) { runBlocking { repo.add(new) } }
    assertFalse(repo.add(new).saved.duplicate)
    assertEquals(4, server.jobs.size)
    assertTrue(repo.add(NewJob("n2", url = "https://example.net/job")).saved.duplicate)
    assertEquals("n1", repo.details.value["n1"]?.id)
  }

  @Test fun notesAreAddedChangedAndDeleted() = runBlocking {
    val repo = data().jobs.apply { refreshJob("j1") }
    fun notes() = repo.details.value["j1"]!!.notes.map { it.text }
    server.loseNextAnswer = true
    assertThrows(IOException::class.java) { runBlocking { repo.addNote("j1", "n2", "Call them") } }
    repo.addNote("j1", "n2", "Call them on Monday")
    assertEquals(listOf("They answer slowly", "Call them on Monday"), notes())
    repo.saveNote("j1", "n2", "Called")
    assertEquals(listOf("They answer slowly", "Called"), notes())
    assertEquals(setOf("j1"), repo.deleteNote("j1", "n2").jobs)
    assertEquals(listOf("They answer slowly"), notes())
  }

  @Test fun onlyChangedFactsAreSentAndEmptiedOnesAreNull() = runBlocking {
    val repo = data().jobs
    repo.save("j1", JsonObject(mapOf("salary" to JsonPrimitive("70 000 EUR"), "deadline" to JsonNull)))
    assertEquals("""{"salary":"70 000 EUR","deadline":null}""", server.sent)
    assertNull(repo.details.value["j1"]!!.deadline)
    assertEquals("70 000 EUR", repo.details.value["j1"]!!.salary)
  }

  @Test fun aJobThatIsGoneLeavesThePhone() = runBlocking {
    val repo = data().jobs.apply { refreshJob("j1") }
    server.jobs.clear()
    assertEquals("No such job", assertThrows(ApiException::class.java) { runBlocking { repo.refreshJob("j1") } }.message)
    assertTrue(repo.details.value.isEmpty())
  }

  @Test fun signingOutEmptiesThePhone() = runBlocking {
    data().run { jobs.show(FILTER_ACTIVE); jobs.refreshJob("j1"); clear(); assertTrue(jobs.details.value.isEmpty()) }
    server.offline = true
    val later = data().jobs
    assertThrows(IOException::class.java) { runBlocking { later.show(FILTER_ACTIVE) } }
    assertTrue(later.shown().isEmpty())
  }

  @Test fun peopleAreAddedChangedAndRemoved() = runBlocking<Unit> {
    val repo = data().jobs
    repo.refreshJob("j1")
    repo.addPerson("j1", Contact("p1", "Sam"))
    assertEquals("the person's own come first", listOf("Sam", "Robin Example"), repo.details.value.getValue("j1").contacts.map { it.name })
    assertFalse("own" in server.sent)
    repo.savePerson("j1", Contact("p1", "Sam", role = "Boss"))
    assertEquals("Boss", server.jobs.getValue("j1").contacts.first { it.id == "p1" }.role)
    repo.deletePerson("j1", "p1")
    assertEquals(listOf("Robin Example"), repo.details.value.getValue("j1").contacts.map { it.name })
  }

  @Test fun deletedJobsAreGoneAtOnce() = runBlocking<Unit> {
    val repo = data().jobs
    repo.show(FILTER_ACTIVE)
    repo.refreshJob("j1")
    val change = repo.delete(listOf("j1"))
    assertTrue(change.canUndo)
    assertEquals(listOf("j3"), repo.list.value.jobs.map { it.id })
    assertEquals(emptyMap<String, Job>(), repo.details.value)
  }

  @Test fun noReminderIsSaidAndNotLeftOut() = runBlocking<Unit> {
    val repo = data().jobs
    repo.submitted("j1")
    assertEquals("{}", server.sent)
    repo.submitted("j1", Sent(1_766_000_000_000, null))
    assertEquals("""{"submittedAt":1766000000000,"followUpAt":null}""", server.sent)
  }
}

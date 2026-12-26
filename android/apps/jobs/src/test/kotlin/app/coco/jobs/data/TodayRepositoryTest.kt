package app.coco.jobs.data

import app.coco.core.network.ApiException
import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayRepositoryTest {
  private val server = FakeServer().apply {
    jobs["j1"] = MAPS
    today = Today(top = listOf(TO_PREPARE), todo = listOf(QUESTION, REWRITE_LINE, TO_SUBMIT), updates = listOf(WORK_FAILED, GOT_REJECTED))
  }
  private val store = CocoStore(JdbcSqlDb())

  /** The quiet refresh after a change is left out (its scope is over), so each test sees only what it asks for. */
  private fun data() = ServerData(SeenStore(store), CoroutineScope(SupervisorJob().apply { cancel() }), EmptyCoroutineContext) { server.api }
  private fun TodayRepository.todo() = state.value.shown?.todo?.map { it.id }

  @Test fun whatWasSeenIsThereOffline() = runBlocking {
    data().today.refresh()
    server.offline = true
    val later = data()
    assertNull(later.today.todo())
    assertThrows(IOException::class.java) { runBlocking { later.today.refresh() } }
    assertEquals(listOf("t3", "t1", "t4"), later.today.todo())
    later.clear()
    assertNull(later.today.todo())
    assertThrows(IOException::class.java) { runBlocking { later.today.refresh() } }
    assertNull("signed out: nothing is kept", later.today.todo())
  }

  @Test fun anItemIsGoneWhileItIsSentAndComesBackInItsPlaceWhenThatFails() = runBlocking {
    val data = data()
    val repo = data.today
    repo.refresh()
    var meanwhile: List<String>? = null
    server.onChange = {
      meanwhile = repo.todo()
      throw IOException("no route")
    }
    assertThrows(IOException::class.java) { runBlocking { data.rewrite(REWRITE_LINE, "Mine") } }
    assertEquals(listOf("t3", "t4"), meanwhile)
    assertEquals(listOf("t3", "t1", "t4"), repo.todo())
    assertTrue(repo.state.value.going.isEmpty())
  }

  @Test fun eachActionSendsWhatTheContractAsksFor() = runBlocking {
    val data = data()
    val repo = data.today
    repo.refresh()
    assertEquals(Change(listOf(1), entries = setOf("e1")), data.answer(QUESTION, "About 200"))
    assertEquals("""{"text":"About 200"}""", server.sent)
    data.rewrite(REWRITE_LINE, "My words")
    assertEquals("""{"text":"My words"}""", server.sent)
    repo.act(WORK_FAILED, "retry")
    assertEquals("POST today/t8/retry", server.calls.last())
    repo.submitted(TO_SUBMIT)
    assertEquals(SUBMITTED, server.jobs.getValue("j1").status)
    assertEquals(emptyList<String>(), repo.todo())
    assertEquals(listOf("t9"), repo.state.value.shown!!.updates.map { it.id })
  }

  @Test fun anAnswerAboutTheOwnerInGeneralChangesNoEntry() = runBlocking {
    val data = data()
    val repo = data.today
    repo.refresh()
    server.answerKeptWith = null
    assertEquals(Change(listOf(1)), data.answer(QUESTION, "About 200"))
  }

  @Test fun whatWasDoneElsewhereStaysAwayAndIsToldInTheServersWords() = runBlocking {
    val data = data()
    val repo = data.today
    repo.refresh()
    server.today = server.today.copy(todo = listOf(TO_SUBMIT))
    val e = assertThrows(Overtaken::class.java) { runBlocking { data.rewrite(REWRITE_LINE, "Mine") } }
    assertEquals("This is done already", e.message)
    assertEquals(listOf("t4"), repo.todo())
  }

  @Test fun aRefusalOfWhatIsStillOpenPutsItBack() = runBlocking {
    val repo = data().today
    repo.refresh()
    server.refusal = "The CV isn't ready"
    val e = assertThrows(ApiException::class.java) { runBlocking { repo.submitted(TO_SUBMIT) } }
    assertEquals("The CV isn't ready", e.message)
    assertEquals(listOf("t3", "t1", "t4"), repo.todo())
  }

  @Test fun theNextOnesComeOnlyWhenAsked() = runBlocking {
    server.today = Today(todo = listOf(QUESTION))
    server.later = listOf(REWRITE_LINE, TO_SUBMIT)
    val data = data()
    data.today.refresh()
    data.today.act(QUESTION, "dismiss")
    assertEquals(emptyList<String>(), data.today.todo())
    assertEquals(2, data.today.state.value.shown!!.remaining)
    data.today.more()
    assertEquals(listOf("t1", "t4"), data.today.todo())
    assertEquals(0, data.today.state.value.shown!!.remaining)
  }

  @Test fun undoingBringsTheItemBack() = runBlocking {
    val data = data()
    data.today.refresh()
    val before = server.today
    val change = data.today.act(REWRITE_LINE, "drop")
    server.today = before
    data.undo(change)
    assertEquals(change.activity, server.undone)
    assertEquals(listOf("t3", "t1", "t4"), data.today.todo())
  }
}

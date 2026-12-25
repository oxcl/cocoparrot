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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRepositoryTest {
  private val server = FakeServer().apply {
    profile = ProfileResponse(Basics("Alex Example"), general = listOf(Material("g1", null, "Likes maps")))
    details["e1"] = SHOP
  }
  private val store = CocoStore(JdbcSqlDb())

  /** The quiet refresh after a change is left out (its scope is over), so each test sees only what it asks for. */
  private fun data() = ServerData(SeenStore(store), CoroutineScope(SupervisorJob().apply { cancel() }), EmptyCoroutineContext) { server.api }
  private fun repo() = data().profile

  @Test fun whatWasSeenIsThereOffline() = runBlocking {
    repo().run { refresh(); refreshEntry("e1") }
    server.offline = true
    val later = repo()
    assertNull(later.profile.value)
    assertThrows(IOException::class.java) { runBlocking { later.refresh() } }
    assertThrows(IOException::class.java) { runBlocking { later.refreshEntry("e1") } }
    assertEquals("Alex Example", later.profile.value?.basics?.name)
    assertEquals(2, later.entries.value["e1"]?.material?.size)
  }

  @Test fun thePhotoIsKeptApartFromTheBasics() = runBlocking {
    val repo = repo().apply { refresh() }
    repo.savePhoto("jpeg".toByteArray())
    assertEquals("jpeg", repo.profile.value!!.basics.photo)
    assertEquals("jpeg", repo.photoFile().decodeToString())
    repo.saveBasics(repo.profile.value!!.basics.copy(name = "Alex"))
    assertEquals(Basics("Alex", photo = "jpeg"), repo.profile.value!!.basics)
    repo.deletePhoto()
    assertEquals("", repo.profile.value!!.basics.photo)
  }

  @Test fun aPhotoIsCutToTheShapeOnTheResume() {
    assertEquals(Photos.Part(0, 0, 720, 960), Photos.shape(720, 960))
    assertEquals(Photos.Part(1250, 0, 1500, 2000), Photos.shape(4000, 2000))
    assertEquals("more is cut below than above", Photos.Part(0, 500, 3000, 4000), Photos.shape(3000, 6000))
  }

  @Test fun addedMaterialIsShownAndCanBeUndone() = runBlocking {
    val data = data()
    val repo = data.profile.apply { refresh(); refreshEntry("e1") }
    val change = repo.addMaterial("m3", "e1", "Mentored two people.")
    assertEquals(3, repo.entries.value["e1"]!!.material.size)
    assertEquals(setOf("e1"), change.entries)
    server.details["e1"] = SHOP // what the undo does on the server
    data.undo(change)
    assertEquals(change.activity, server.undone)
    assertEquals(2, repo.entries.value["e1"]!!.material.size)
  }

  @Test fun aRetryAfterALostAnswerAddsOnceAndKeepsTheLatestText() = runBlocking {
    val repo = repo().apply { refresh() }
    server.loseNextAnswer = true
    assertThrows(IOException::class.java) { runBlocking { repo.addMaterial("m9", null, "First words") } }
    val change = repo.addMaterial("m9", null, "Better words")
    assertEquals(listOf("Better words"), server.profile.general.filter { it.id == "m9" }.map { it.text })
    assertEquals("Better words", repo.profile.value!!.general.single { it.id == "m9" }.text)
    assertTrue(change.canUndo)
  }

  @Test fun materialMovesFromAnEntryToGeneral() = runBlocking {
    val repo = repo().apply { refresh(); refreshEntry("e1") }
    repo.saveMaterial(SHOP.material.first(), null, "Moved the checkout to a queue.")
    assertEquals(listOf("m2"), repo.entries.value["e1"]!!.material.map { it.id })
    assertEquals(listOf("g1", "m1"), repo.profile.value!!.general.map { it.id })
  }

  @Test fun aNewEntryIsInTheListWithItsCounts() = runBlocking {
    val repo = repo().apply { refresh() }
    repo.addEntry(NewEntry("e2", PROJECT, false, EntryData(title = "Bird map")))
    assertEquals(listOf("e1", "e2"), repo.profile.value!!.entries.map { it.id })
    assertEquals(EntryCounts(2, 1, 1), repo.profile.value!!.entries.first().counts)
  }

  @Test fun aDeletedEntryIsGoneAndItsUndoBringsItBackWhole() = runBlocking {
    val data = data()
    val repo = data.profile.apply { refresh(); refreshEntry("e1") }
    val change = repo.deleteEntry("e1")
    assertTrue(repo.profile.value!!.entries.isEmpty())
    assertTrue(repo.entries.value.isEmpty())
    server.details["e1"] = SHOP
    data.undo(change)
    assertEquals(SHOP.material, repo.entries.value["e1"]!!.material)
  }

  @Test fun anEntryDeletedElsewhereLeavesTheList() = runBlocking {
    val repo = repo().apply { refresh(); refreshEntry("e1") }
    server.details.clear()
    val e = assertThrows(ApiException::class.java) { runBlocking { repo.refreshEntry("e1") } }
    assertEquals(404, e.status)
    assertFalse("e1" in repo.entries.value)
    assertTrue(repo.profile.value!!.entries.isEmpty())
  }

  @Test fun signingOutEmptiesThePhone() = runBlocking {
    val data = data()
    val repo = data.profile.apply { refresh() }
    data.clear()
    assertNull(repo.profile.value)
    server.offline = true
    val later = repo()
    assertThrows(IOException::class.java) { runBlocking { later.refresh() } }
    assertNull(later.profile.value)
  }

  @Test fun changesMadeTogetherAreUndoneLatestFirst() {
    assertEquals(Change(listOf(3, 2, 1), setOf("a", "b")), Change(listOf(1), setOf("a")) + Change(listOf(3, 2), setOf("b")))
  }
}

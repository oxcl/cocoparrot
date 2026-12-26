package app.coco.mail

import app.coco.core.network.CocoJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** What is written is never lost: against a server in memory that can be out of reach, or change things on its own. */
class DraftBoxTest {
  @get:Rule val folder = TemporaryFolder()
  private val scope = CoroutineScope(Dispatchers.Default)
  @After fun stop() = scope.cancel()

  private val there = LinkedHashMap<String, Draft>()
  private val files = mutableListOf<String>()
  private var offline = false
  /** The next request of this kind is done, but its answer never comes back. */
  private var lost: String? = null
  private var refusal: String? = null

  private val engine = MockEngine { req ->
    if (offline) throw IOException("offline")
    val parts = req.url.encodedPath.removePrefix("/api/drafts").split('/').filter { it.isNotEmpty() }
    val id = parts.getOrNull(0)
    val d = there[id]
    val step = parts.getOrNull(1) ?: if (id == null) "list" else if (req.method == HttpMethod.Delete) "delete" else "save"
    val body = req.body.toByteArray()
    val answer: Pair<Int, String> = when (step) {
      "list" -> 200 to CocoJson.encodeToString(DraftList.serializer(), DraftList(there.values.filter { it.state in listOf("draft", "queued") }))
      "delete" -> { there.remove(id); 200 to "{}" }
      "files" -> if (d?.state != "draft") CONFLICT else { files += "$id/${parts[2]}=${String(body)}"; 200 to "{}" }
      "send" -> when {
        d == null -> CONFLICT
        refusal != null -> 400 to """{"error":"$refusal","code":"refused"}"""
        else -> { if (d.state == "draft") there[id!!] = d.copy(state = "queued"); 200 to "{}" }
      }
      "cancel" -> if (d?.state != "queued") CONFLICT else { there[id!!] = d.copy(state = "draft"); 200 to CocoJson.encodeToString(Draft.serializer(), there[id]!!) }
      else -> {
        val sent = CocoJson.decodeFromString(Draft.serializer(), String(body))
        when {
          (d?.rev ?: 0) == sent.rev && (d == null || d.state == "draft") -> { there[id!!] = sent.copy(id = id, rev = sent.rev + 1, state = "draft"); 200 to """{"rev":${sent.rev + 1}}""" }
          d?.state == "draft" && d.content == sent.content -> 200 to """{"rev":${d.rev}}"""
          else -> CONFLICT
        }
      }
    }
    if (lost == step) { lost = null; throw IOException("no answer") }
    json(answer)
  }

  private fun MockRequestHandleScope.json(a: Pair<Int, String>) = respond(a.second, HttpStatusCode.fromValue(a.first), headersOf(HttpHeaders.ContentType, "application/json"))
  private val api = MailApi("https://mail.test", null, engine)
  private fun box() = DraftBox(folder.root, { api }, scope)
  private val draft = Draft(id = "11111111-1111-1111-1111-111111111111", account = 1, to = "a@b.co", subject = "Hi", text = "One")
  private val texts get() = there.values.map { it.text }.sorted()
  private fun written(box: DraftBox) = Thread.sleep(300).also { box.drafts.value } // the files are written behind

  @Test fun whatIsWrittenOfflineSurvivesTheApp_andGoesOutLater() = runBlocking {
    offline = true
    val first = box()
    first.send(draft)
    assertFalse(first.sync())
    assertEquals("waiting", first.find(draft.id)!!.state)
    written(first)
    val next = box()
    assertEquals("waiting", next.find(draft.id)!!.state)
    offline = false
    assertTrue(next.sync())
    assertEquals("queued", there.values.single().state)
    assertEquals("queued", next.find(draft.id)!!.state)
  }

  @Test fun aMailIsSentOnce_alsoWhenTheAnswerIsLost() = runBlocking {
    val box = box()
    lost = "send"
    box.send(draft)
    assertFalse(box.sync())
    there[draft.id] = there[draft.id]!!.copy(state = "sent") // it has gone meanwhile
    assertTrue(box.sync())
    assertEquals(1, there.size)
  }

  @Test fun aSaveWhoseAnswerIsLostIsNotTakenForAnotherDevices() = runBlocking {
    val box = box()
    lost = "save"
    box.changed(draft)
    assertFalse(box.sync())
    box.changed(draft.copy(text = "Two"))
    assertTrue(box.sync())
    assertEquals(listOf("Two"), texts)
  }

  @Test fun writtenOnTwoDevices_bothVersionsStay() = runBlocking {
    val box = box()
    box.changed(draft); box.sync()
    there[draft.id] = there[draft.id]!!.copy(text = "Theirs", rev = 9)
    box.changed(draft.copy(text = "Mine"))
    assertTrue(box.sync())
    assertEquals(listOf("Mine", "Theirs"), texts)
    // The form still knows it by its old id, and goes on with its own version.
    assertEquals("Mine", box.find(draft.id)!!.text)
    box.changed(draft.copy(text = "Mine too")); box.sync()
    assertEquals(listOf("Mine too", "Theirs"), texts)
  }

  @Test fun filesGoBeforeTheMail_andNotBeyondItsLimit() = runBlocking {
    val box = box()
    val f = box.addFile(draft, "a.txt", "text/plain", "abc".byteInputStream())!!
    assertEquals(3, f.size)
    val with = draft.copy(files = listOf(f))
    box.send(with)
    assertTrue(box.sync())
    assertEquals(listOf("${draft.id}/${f.id}=abc"), files)
    assertEquals(listOf(f), there.values.single().files)
    assertNull(box.addFile(draft.copy(files = listOf(f.copy(size = MAX_FILES_BYTES))), "b", "x/y", "b".byteInputStream()))
  }

  @Test fun aFileAddedWhileTheDraftIsSavedStays() = runBlocking {
    val box = box()
    repeat(30) { round ->
      val id = "$round"
      val first = box.addFile(draft.copy(id = id), "a", "text/plain", "a".byteInputStream())!!
      box.changed(draft.copy(id = id, files = listOf(first)))
      val saving = launch(Dispatchers.IO) { box.sync() }
      val second = withContext(Dispatchers.IO) { box.addFile(draft.copy(id = id), "b", "text/plain", "b$round".byteInputStream())!! }
      saving.join()
      delay(5) // what the server has is cleared away
      box.changed(draft.copy(id = id, files = listOf(first, second)))
      assertTrue(box.sync())
      assertTrue("$round", "$id/${second.id}=b$round" in files)
    }
  }

  @Test fun signingOutLosesOnlyWhatTheServerCannotGet() = runBlocking {
    val box = box()
    box.changed(draft)
    assertFalse(box.hasUnsaved())
    offline = true
    box.changed(draft.copy(text = "Two"))
    assertTrue(box.hasUnsaved())
    box.discard(draft.id)
    assertFalse(box.hasUnsaved())
  }

  @Test fun undoTakesItBack_beforeAndAfterTheServerHasIt() = runBlocking {
    val box = box()
    offline = true
    box.send(draft); box.sync()
    assertEquals("One", box.cancel(draft.id).text)
    assertEquals("draft", box.find(draft.id)!!.state)
    offline = false
    box.send(draft); box.sync()
    assertEquals("One", box.cancel(draft.id).text)
    assertEquals("draft", there.values.single().state)
    assertEquals("draft", box.find(draft.id)!!.state)
  }

  @Test fun aRefusedMailIsADraftAgain_andSaysWhy() = runBlocking {
    val box = box()
    refusal = "No such address."
    val told = async(Dispatchers.Default) { withTimeout(5_000) { box.unsent.first() } }
    Thread.sleep(100)
    box.send(draft)
    assertTrue(box.sync())
    assertTrue(told.await().message.contains("No such address."))
    assertEquals("draft", box.find(draft.id)!!.state)
  }

  @Test fun oneThatFailedOnTheServerIsTold() = runBlocking {
    val box = box()
    box.send(draft); box.sync(); box.refresh()
    val told = async(Dispatchers.Default) { withTimeout(5_000) { box.unsent.first() } }
    Thread.sleep(100)
    there[draft.id] = there[draft.id]!!.copy(state = "draft", error = "Mailbox full.")
    box.refresh()
    assertTrue(told.await().message.contains("Mailbox full."))
    assertEquals("Mailbox full.", box.find(draft.id)!!.error)
  }

  @Test fun discardedOffline_itGoesFromTheServerLater() = runBlocking {
    val box = box()
    box.changed(draft); box.sync()
    offline = true
    box.discard(draft.id)
    assertNull(box.find(draft.id))
    offline = false
    assertTrue(box.sync())
    assertEquals(0, there.size)
  }

  @Test fun anotherPersonDoesNotGetThem() = runBlocking {
    offline = true
    val box = box()
    box.belongsTo("1"); box.changed(draft); box.belongsTo("1")
    assertNotEquals(null, box.find(draft.id))
    box.belongsTo("2")
    assertNull(box.find(draft.id))
  }

  private companion object {
    val CONFLICT = 409 to """{"error":"changed","code":"conflict"}"""
  }
}

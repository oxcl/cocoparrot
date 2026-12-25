package app.coco.jobs.data

import app.coco.core.network.ApiException
import app.coco.core.push.PushRegistration
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsApiTest {
  private val json = headersOf("Content-Type", "application/json")
  private fun api(engine: MockEngine) = JobsApi({ "https://j.test/" }, Token(), engine)

  @Test fun readsTheProfileAndIgnoresWhatItDoesNotKnow() = runTest {
    val engine = MockEngine { req ->
      assertEquals("https://j.test/api/profile", req.url.toString())
      assertEquals("Bearer t1", req.headers["Authorization"])
      respond(
        """{"basics":{"name":"Alex Example","email":"alex@example.org","shoeSize":43,"links":[{"label":"Site","url":"https://example.org"}],
          "intros":[],"languages":[{"id":"l1","language":"German","level":"B2"}]},
          "entries":[{"id":"e1","type":"job","onCv":false,"data":{"organization":"Example Shop","end":null,"mood":"good"},"counts":{"material":2,"bullets":1,"documents":0},"createdAt":1,"updatedAt":2}],
          "general":[{"id":"m1","entryId":null,"text":"Likes maps","addedBy":"Repo reader","source":{"repository":"example/maps"},"createdAt":1,"updatedAt":1}]}""",
        headers = json,
      )
    }
    val p = api(engine).profile()
    assertEquals("B2", p.basics.languages.single().level)
    assertEquals(EntryCounts(2, 1, 0), p.entries.single().counts)
    assertNull(p.entries.single().data.end)
    assertFalse(p.entries.single().onCv)
    assertEquals("example/maps", p.general.single().source?.repository)
  }

  @Test fun generalMaterialSaysNullAndTheAnswerCarriesTheActivity() = runTest {
    val engine = MockEngine { req ->
      assertEquals("""{"id":"m1","entryId":null,"text":"Likes maps"}""", req.body.toByteArray().decodeToString())
      respond("""{"id":"m1","entryId":null,"text":"Likes maps"}""", HttpStatusCode.Created, headersOf("Content-Type" to listOf("application/json"), "X-Activity" to listOf("12, 13")))
    }
    val changed = api(engine).addMaterial("m1", null, "Likes maps")
    assertEquals(listOf(12L, 13L), changed.activity)
    assertEquals("the latest is undone first", listOf(13L, 12L), changed.undoOrder)
  }

  @Test fun movingMaterialToGeneralSaysNull() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Put, req.method)
      assertEquals("""{"text":"Likes maps","entryId":null}""", req.body.toByteArray().decodeToString())
      respond("""{"id":"m1","text":"Likes maps"}""", headers = json)
    }
    assertTrue(api(engine).saveMaterial("m1", null, "Likes maps").activity.isEmpty())
  }

  @Test fun aFileIsTheBodyWithItsOwnType() = runTest {
    val engine = MockEngine { req ->
      assertEquals("https://j.test/api/profile/entries/e1/documents?name=My+letter.pdf&id=d1", req.url.toString())
      assertEquals("application/pdf", (req.body.contentType ?: req.headers["Content-Type"]).toString())
      assertArrayEquals(byteArrayOf(1, 2, 3), req.body.toByteArray())
      respond("""{"id":"d1","entryId":"e1","name":"My letter.pdf","mime":"application/pdf","size":3,"createdAt":5}""", HttpStatusCode.Created, json)
    }
    assertEquals("My letter.pdf", api(engine).addDocument("d1", "e1", "My letter.pdf", "application/pdf", byteArrayOf(1, 2, 3)).value.name)
  }

  @Test fun basicsAreSentWithoutTheLanguages() = runTest {
    val engine = MockEngine { req ->
      assertEquals("""{"name":"Alex","email":"","phone":"","location":"","links":[],"visa":"","earliestStart":"","intros":[],"skillGroups":[]}""", req.body.toByteArray().decodeToString())
      respond("""{"name":"Alex","languages":[{"id":"l1","language":"German","level":"B2"}]}""", headers = json)
    }
    assertEquals("Alex", api(engine).saveBasics(Basics(name = "Alex", languages = listOf(Language("l1", "German", "B2")))).value.name)
  }

  @Test fun readsAJobWithEverythingInIt() = runTest {
    val engine = MockEngine {
      respond(
        """{"id":"j1","title":"Kotlin developer","company":"Example Maps","status":"preparing","verdict":"apply","postedOn":"2026-12-20","needsDetails":false,"url":null,
          "run":{"id":"r1","purpose":"Morning search"},"research":{"product":"Maps","stack":"unknown","researchedAt":5},
          "contacts":[{"id":"c1","name":"Robin Example","role":"Lead"}],
          "cv":{"intro":null,"entries":[{"id":"e1","heading":"Example Shop","bullets":[{"id":"b1","text":"x","author":"owner"}]}],"pdf":null},
          "answers":[{"id":"a1","question":"Why us?","text":"Maps","author":"ai","draft":null}],
          "items":[{"id":"i1","type":"rewrite","section":"todo","job":{"id":"j1","title":"Kotlin developer","company":"Example Maps","url":null},"title":"Rewrite","why":"A draft","createdAt":1,"data":{"kind":"bullet","draft":"d","sources":[{"id":"m1","text":"t"}]}}],
          "activity":[{"id":7,"at":1,"actor":"system","action":"job.status","kind":"other","summary":"Preparing","canUndo":true,"before":{"status":"shortlisted"}}]}""",
        headers = json,
      )
    }
    val job = api(engine).job("j1")
    assertEquals("Example Shop", job.cv!!.entries.single().heading)
    assertEquals("bullet", job.items.single().data.kind)
    assertEquals(7L, job.activity.single().id)
  }

  @Test fun listsJobsAPageAtATime() = runTest {
    val engine = MockEngine { req ->
      assertEquals("https://j.test/api/jobs?filter=active&q=maps&cursor=c2", req.url.toString())
      respond("""{"jobs":[{"id":"j1","title":"Kotlin developer"}],"next":null,"counts":{"active":51}}""", headers = json)
    }
    val page = api(engine).jobs("active", "maps", "c2")
    assertEquals(51, page.counts["active"])
    assertNull(page.next)
  }

  @Test fun serverErrorsKeepTheirMessage() {
    val engine = MockEngine { respond("""{"error":"Changed since then"}""", HttpStatusCode.Conflict, json) }
    val e = assertThrows(ApiException::class.java) { runBlocking { api(engine).undo(4) } }
    assertEquals(409, e.status)
    assertEquals("Changed since then", e.message)
  }

  @Test fun registeringSaysHowThePhoneIsReached_withAnAddressOnlyWhereThereIsOne() = runTest {
    val bodies = mutableListOf<String>()
    val api = api(MockEngine { req ->
      bodies += String(req.body.toByteArray())
      respond("""{"deviceId":"d1"}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    })
    api.registerDevice(DeviceRequest("installation-0001", "Pixel", PushRegistration("socket")))
    api.registerDevice(DeviceRequest("installation-0001", "Pixel", PushRegistration("fcm", "token-1234")))
    assertEquals(
      listOf(
        """{"installationId":"installation-0001","name":"Pixel","push":{"transport":"socket"}}""",
        """{"installationId":"installation-0001","name":"Pixel","push":{"transport":"fcm","token":"token-1234"}}""",
      ),
      bodies,
    )
  }
}

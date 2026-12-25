package app.coco.birthday.data

import app.coco.core.network.ApiException
import app.coco.core.network.BearerTokenProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Token : BearerTokenProvider {
  override suspend fun accessToken() = "tok"
  override suspend fun refreshAfterRejected(rejected: String): String? = null
}

class BirthdayApiTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")

  @Test fun listsPeopleWithTheBearerToken() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Get, req.method)
      assertEquals("https://b.test/api/v1/people", req.url.toString())
      assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
      respond(
        """{"today":"2026-12-19","people":[{"id":"p1","name":"Ali","starred":true,"contactKey":null,"notes":"",
          "events":[{"id":"e1","kind":"birthday","label":"","month":12,"day":22,"year":1990,"next":"2026-12-22","daysAway":3,"turning":36}]}]}""",
        headers = json,
      )
    }
    val r = BirthdayApi({ "https://b.test/" }, Token(), engine).people()
    assertEquals("2026-12-19", r.today)
    assertEquals("Ali", r.people.single().name)
    assertEquals(3, r.people.single().soonest.daysAway)
    assertEquals(36, r.people.single().events.single().turning)
  }

  @Test fun createsAPersonFromItsFields() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Post, req.method)
      assertEquals("https://b.test/api/v1/people", req.url.toString())
      val body = String(req.body.toByteArray())
      assert(""""name":"Ali"""" in body) { body }
      assert(""""contactKey":"k1"""" in body) { body }
      assert(""""kind":"birthday"""" in body) { body }
      respond("""{"id":"p9","name":"Ali","events":[{"kind":"birthday","month":7,"day":14}]}""", HttpStatusCode.Created, json)
    }
    val saved = BirthdayApi({ "https://b.test" }, Token(), engine)
      .createPerson(PersonDto(name = "Ali", contactKey = "k1", events = listOf(EventDto(BIRTHDAY, month = 7, day = 14))))
    assertEquals("p9", saved.id)
  }

  @Test fun savesSeveralReminderHours() = runTest {
    val engine = MockEngine { req ->
      assertEquals(HttpMethod.Put, req.method)
      assertEquals("""{"timeZone":"Asia/Yerevan","notifyHours":[9,18],"daysBefore":3}""", String(req.body.toByteArray()))
      respond("""{"timeZone":"Asia/Yerevan","notifyHours":[9,18],"daysBefore":3}""", headers = json)
    }
    val settings = SettingsDto("Asia/Yerevan", listOf(9, 18), 3)
    assertEquals(settings, BirthdayApi({ "https://b.test" }, Token(), engine).saveSettings(settings))
  }

  @Test fun serverErrorsKeepTheirMessage() = runTest {
    val engine = MockEngine { respond("""{"error":"That contact is already added"}""", HttpStatusCode.Conflict, json) }
    val e = assertThrows(ApiException::class.java) {
      kotlinx.coroutines.runBlocking { BirthdayApi({ "https://b.test" }, Token(), engine).createPerson(PersonDto(name = "x", events = listOf(EventDto(BIRTHDAY, month = 1, day = 1)))) }
    }
    assertEquals(409, e.status)
    assertEquals("That contact is already added", e.message)
  }

  @Test fun failuresReadLikeWords() {
    assertEquals("Couldn't reach b.test. Check your connection.", java.net.ConnectException("failed to connect to b.test/1.2.3.4 (port 443)").reason("https://b.test/"))
    assertEquals("That contact is already added", ApiException(409, "That contact is already added", "That contact is already added").reason("https://b.test"))
  }
}

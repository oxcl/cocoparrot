package app.coco.pills.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.store.JdbcSqlDb
import app.coco.pills.core.Pill
import app.coco.pills.core.Schedule
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class Token : BearerTokenProvider {
  override suspend fun accessToken() = "tok"
  override suspend fun refreshAfterRejected(rejected: String): String? = null
}

class SyncEngineTest {
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private val pill = Pill("pill-0001", "Vitamin D", schedule = Schedule.Calendar(1, "day", listOf("08:00"), "2026-12-20"), startAt = 0, restockThreshold = 5.0, updatedAt = 0)

  @Test fun sendsLocalChangesAndTakesTheRemoteOnes() = runTest {
    val repo = PillsRepository(JdbcSqlDb(LocalDb.SCHEMA)) { 1_000L }
    repo.createPill(pill, 30.0)
    var requests = 0
    val engine = MockEngine { req ->
      requests++
      assertEquals("https://p.test/api/v1/sync", req.url.toString())
      assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
      val body = String(req.body.toByteArray())
      if (requests == 1) assertTrue(body, """"pills":[]""" in body) // what the server has comes first
      if (requests == 2) {
        assertTrue(body, """"id":"pill-0001"""" in body)
        assertTrue(body, """"kind":"start"""" in body)
      }
      respond("""{"cursor":9,"more":false,"pills":[{"id":"other-0002","deleted":true,"updatedAt":5}],"doses":[],"stock":[]}""", headers = json)
    }
    SyncEngine(repo, { Owner("1@https://a.test", "mia") }) { PillsApi({ "https://p.test/" }, Token(), engine) }.sync()
    assertEquals(2, requests)
    assertEquals(9, repo.cursor)
    assertTrue(repo.dirty(100).isEmpty)
  }
}

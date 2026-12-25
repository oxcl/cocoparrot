package app.coco.dialer.data

import app.coco.core.network.BearerTokenProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DialerApiTest {
  private object Token : BearerTokenProvider {
    override suspend fun accessToken() = "tok"
    override suspend fun refreshAfterRejected(rejected: String): String? = null
  }
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private var body = ""
  private val api = DialerApi({ "https://d.test/" }, Token, MockEngine { req ->
    assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
    if (req.method == HttpMethod.Get) {
      assertEquals("https://d.test/api/v1/changes?since=7", req.url.toString())
      respond("""{"changes":[{"id":"a","rev":8,"name":"Anna","company":"","notes":"","starred":true,"phones":[{"value":"1","label":"Mobile"}],"emails":[],"updatedAt":5},{"id":"b","rev":9,"deleted":true}],"rev":9,"more":false}""", headers = json)
    } else {
      body = String(req.body.toByteArray())
      respond("""{"saved":[{"id":"a","rev":10}],"stale":["b"]}""", headers = json)
    }
  })

  @Test fun reads() = runTest {
    val page = api.changes(7)
    assertEquals(card("Anna", "1").copy(starred = true), page.changes[0].card)
    assertEquals(true, page.changes[1].deleted)
  }

  @Test fun sends() = runTest {
    assertEquals(UploadResult(listOf(Saved("a", 10)), listOf("b")), api.upload(listOf(Upload("a", 8, card("Anna", "1")), Upload("b", 9, null))))
    assertEquals(
      """{"changes":[{"id":"a","base":8,"deleted":false,"name":"Anna","company":"","notes":"","starred":false,"phones":[{"value":"1","label":"Mobile"}],"emails":[]},""" +
        """{"id":"b","base":9,"deleted":true,"name":"","company":"","notes":"","starred":false,"phones":[],"emails":[]}]}""",
      body,
    )
  }
}

package app.coco.mail

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a mail can be sent from is known offline too, after the app was closed. */
class SendersTest {
  @get:Rule val folder = TemporaryFolder()
  private var offline = false
  private var accounts = """[{"id":1,"email":"b.co","provider":"domain"},{"id":2,"email":"me@mail.test","provider":"google"}]"""
  private val api = MailApi("https://mail.test", null, MockEngine { req ->
    if (offline) throw IOException("offline")
    val body = if (req.url.encodedPath.endsWith("/aliases")) """{"domain":"b.co","aliases":[{"address":"jobs@b.co","enabled":true},{"address":"old@b.co","enabled":false}]}""" else accounts
    respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
  })
  private fun senders() = Senders(File(folder.root, "senders.json")) { api }

  @Test fun keptForOffline_untilSignOut() = runBlocking {
    val first = senders()
    first.refresh()
    assertEquals(listOf("jobs@b.co"), first.refreshOwn(1)) // a disabled one isn't offered
    offline = true
    val next = senders()
    assertTrue(runCatching { next.refresh() }.isFailure)
    assertEquals(listOf(1, 2), next.accounts.map { it.id })
    assertEquals(listOf("jobs@b.co"), next.own(1))
    next.clear()
    assertEquals(emptyList<Account>(), senders().accounts)
  }

  @Test fun aRemovedDomainTakesItsAddressesAlong() = runBlocking {
    val s = senders()
    s.refresh(); s.refreshOwn(1)
    accounts = "[]"
    s.refresh()
    assertEquals(emptyList<String>(), s.own(1))
  }
}

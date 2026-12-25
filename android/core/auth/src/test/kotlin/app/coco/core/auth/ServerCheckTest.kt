package app.coco.core.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ServerCheckTest {
  private val asked = mutableListOf<String>()

  private val engine = MockEngine { req ->
    asked += req.url.toString()
    when (req.url.host) {
      "auth.test" -> respond("""{"ok":true}""")
      "app.test" -> respond("""{"status":"ok","env":"production"}""")
      "website.test" -> respond("<html>Welcome</html>")
      "moved.test" -> respond("", HttpStatusCode.MovedPermanently)
      "broken.test" -> respond("oops", HttpStatusCode.BadGateway)
      "typo.test" -> throw UnknownHostException("typo.test")
      "selfsigned.test" -> throw SSLHandshakeException("bad certificate")
      else -> throw IOException("connection refused")
    }
  }

  private suspend fun check(auth: String, server: String) = ServerCheck(allowLocalHttp = false, engine = engine).check(auth, server)
  private suspend fun errorFor(server: String) = check("auth.test", server).serverError

  @Test fun bothFound_givesTheirAddresses_withHttpsFilledIn() = runTest {
    val r = check(" auth.test/ ", "https://app.test/base")
    assertEquals(ServerUrls("https://auth.test", "https://app.test/base"), r.servers)
    assertEquals(setOf("https://auth.test/health", "https://app.test/base/health"), asked.toSet())
  }

  @Test fun eachFieldSaysWhatIsWrongWithIt() = runTest {
    val r = check("", "http://app.test")
    assertEquals("Enter an address.", r.authError)
    assertEquals("The URL must start with https://.", r.serverError)
    assertNull(r.servers)
    assertEquals(emptyList<String>(), asked)

    assertEquals("website.test answers, but it isn't a Coco server. Check the address.", errorFor("website.test"))
    assertEquals("moved.test answers, but it isn't a Coco server. Check the address.", errorFor("moved.test"))
    assertEquals("broken.test has a problem right now (502). Try again in a moment.", errorFor("broken.test"))
    assertEquals("There is no server called typo.test. Check the spelling and your internet connection.", errorFor("typo.test"))
    assertEquals("The connection to selfsigned.test isn't secure: its certificate isn't valid.", errorFor("selfsigned.test"))
    assertEquals("Couldn't reach down.test:8443. Check the address and your internet connection.", errorFor("down.test:8443"))
  }
}

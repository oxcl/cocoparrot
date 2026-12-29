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
      "app.test" -> respond("""{"status":"ok","env":"production"}""")
      "website.test" -> respond("<html>Welcome</html>")
      "moved.test" -> respond("", HttpStatusCode.MovedPermanently)
      "broken.test" -> respond("oops", HttpStatusCode.BadGateway)
      "typo.test" -> throw UnknownHostException("typo.test")
      "selfsigned.test" -> throw SSLHandshakeException("bad certificate")
      else -> throw IOException("connection refused")
    }
  }

  private suspend fun check(address: String) = ServerCheck(allowLocalHttp = false, engine = engine).check(address, "birthday")
  private suspend fun errorFor(address: String) = check(address).error

  @Test fun found_givesWhereAuthAndTheAppAre_withHttpsFilledIn() = runTest {
    assertEquals(ServerUrls("https://app.test/auth", "https://app.test/birthday"), check(" app.test/ ").servers)
    assertEquals(listOf("https://app.test/auth/health"), asked)
  }

  @Test fun itSaysWhatIsWrong() = runTest {
    assertEquals("Enter an address.", errorFor(""))
    assertEquals("The URL must start with https://.", errorFor("http://app.test"))
    assertNull(check("http://app.test").servers)
    assertEquals(emptyList<String>(), asked)

    assertEquals("website.test answers, but it isn't a Coco server. Check the address.", errorFor("website.test"))
    assertEquals("moved.test answers, but it isn't a Coco server. Check the address.", errorFor("moved.test"))
    assertEquals("broken.test has a problem right now (502). Try again in a moment.", errorFor("broken.test"))
    assertEquals("There is no server called typo.test. Check the spelling and your internet connection.", errorFor("typo.test"))
    assertEquals("The connection to selfsigned.test isn't secure: its certificate isn't valid.", errorFor("selfsigned.test"))
    assertEquals("Couldn't reach down.test:8443. Check the address and your internet connection.", errorFor("down.test:8443"))
  }
}

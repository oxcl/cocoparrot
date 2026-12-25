package app.coco.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlRuleTest {
  private fun error(url: String, debug: Boolean = false) = ServerUrlRule.check(url, debug).exceptionOrNull()?.message

  @Test fun https_isAccepted_andNormalized() {
    assertEquals("https://auth.cocoparrot.com", ServerUrlRule.check("  https://auth.cocoparrot.com/ ", false).getOrThrow())
    assertEquals("https://example.com:8443/base", ServerUrlRule.check("https://example.com:8443/base/", false).getOrThrow())
    assertTrue(ServerUrlRule.isValid("HTTPS://Example.com", false))
  }

  @Test fun plainHttp_onlyToLocalhostOrTheEmulator_andOnlyInDebug() {
    assertTrue(ServerUrlRule.isValid("http://10.0.2.2:8787", allowLocalHttp = true))
    assertTrue(ServerUrlRule.isValid("http://localhost:8787", allowLocalHttp = true))
    assertEquals("Plain http is only allowed in debug builds", error("http://10.0.2.2:8787", debug = false))
    assertEquals("The URL must start with https://", error("http://auth.cocoparrot.com", debug = true))
    assertEquals("The URL must start with https://", error("http://192.168.1.5", debug = true))
  }

  @Test fun everythingElse_isRefused() {
    assertFalse(ServerUrlRule.isValid("ftp://example.com", true))
    assertEquals("Start the URL with https://", error("example.com"))
    assertEquals("The URL can't contain a user name or password", error("https://user:pw@example.com"))
    assertEquals("The URL can't contain ? or #", error("https://example.com/?next=evil"))
    assertEquals("The URL can't contain ? or #", error("https://example.com/#x"))
    assertEquals("That isn't a valid URL", error("https://exa mple.com"))
    assertEquals("The URL needs a host name", error("https:///path"))
  }
}

package app.coco.core.auth

import app.coco.core.network.ApiException
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthErrorsTest {
  private fun describe(status: Int, body: String) = AuthErrors.describe(ApiException.from(status, body), "Coco Mail")

  @Test fun eachCodeHasAFriendlyMessage() {
    assertEquals("Wrong username or password.", describe(401, """{"error":"invalid_credentials"}"""))
    assertEquals("This Coco account doesn't have access to Coco Mail. Ask the owner to give you access.", describe(403, """{"error":"app_not_allowed"}"""))
    assertEquals("That code didn't work. Check the code and try again.", describe(401, """{"error":"invalid_code"}"""))
    assertEquals("That took too long. Sign in again.", describe(401, """{"error":"mfa_expired"}"""))
    assertEquals("You were signed out. Sign in again.", describe(401, """{"error":"invalid_grant"}"""))
    assertEquals("The sign-in server has a problem (503). Try again in a moment.", describe(503, "oops"))
    assertEquals("Couldn't reach the server. Check your connection.", AuthErrors.describe(java.net.UnknownHostException("auth.test"), "Coco Mail"))
  }

  @Test fun rateLimit_saysWhenToTryAgain() {
    assertEquals("Too many attempts. Try again in 45 seconds.", describe(429, """{"error":"rate_limited","retryAfter":45}"""))
    assertEquals("Too many attempts. Try again in 2 minutes.", describe(429, """{"error":"rate_limited","retryAfter":90}"""))
    assertEquals("Too many attempts. Try again later.", describe(429, """{"error":"rate_limited"}"""))
  }

  @Test fun durations() {
    assertEquals("a second", AuthErrors.duration(1))
    assertEquals("59 seconds", AuthErrors.duration(59))
    assertEquals("a minute", AuthErrors.duration(60))
    assertEquals("2 minutes", AuthErrors.duration(61))
  }

  @Test fun passwordRules() {
    assertEquals(null, PasswordRules.check("correct horse battery", "correct horse battery"))
    assertEquals(true, PasswordRules.check("short", "short") != null)
    assertEquals(true, PasswordRules.check("correct horse battery", "correct horse batterx") != null)
  }
}

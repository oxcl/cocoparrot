package app.coco.core.auth

import java.net.URI

/**
 * Server URLs must be https. Plain http is allowed only to the emulator's host (10.0.2.2) or localhost, and only in
 * debug builds (for `wrangler dev`). The release network security config refuses cleartext anyway.
 */
object ServerUrlRule {
  private val localHosts = setOf("localhost", "10.0.2.2")

  /** The URL normalized (trimmed, no trailing slash), or an error message. */
  fun check(input: String, allowLocalHttp: Boolean): Result<String> {
    val url = input.trim().trimEnd('/')
    val uri = runCatching { URI(url) }.getOrNull() ?: return fail("That isn't a valid URL")
    val scheme = uri.scheme?.lowercase() ?: return fail("Start the URL with https://")
    val host = uri.host?.lowercase()
    if (host.isNullOrEmpty()) return fail("The URL needs a host name")
    if (uri.rawUserInfo != null) return fail("The URL can't contain a user name or password")
    if (uri.rawQuery != null || uri.rawFragment != null) return fail("The URL can't contain ? or #")
    return when {
      scheme == "https" -> Result.success(url)
      scheme == "http" && host in localHosts && allowLocalHttp -> Result.success(url)
      scheme == "http" && host in localHosts -> fail("Plain http is only allowed in debug builds")
      else -> fail("The URL must start with https://")
    }
  }

  /** What a person types for an address: "auth.example.com" means https. */
  fun withScheme(input: String): String = input.trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }

  fun isValid(input: String, allowLocalHttp: Boolean) = check(input, allowLocalHttp).isSuccess

  private fun fail(message: String) = Result.failure<String>(IllegalArgumentException(message))
}

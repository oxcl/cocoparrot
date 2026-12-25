package app.coco.core.auth

import app.coco.core.network.ApiException
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException

/** Coco Auth error codes as sentences a person can act on. */
object AuthErrors {
  fun describe(e: Throwable, appName: String): String = when (e) {
    is ApiException -> when (e.code) {
      "invalid_credentials" -> "Wrong username or password."
      "app_not_allowed" -> "This Coco account doesn't have access to $appName. Ask the owner to give you access."
      "rate_limited" -> "Too many attempts. " + (retryAfterSeconds(e)?.let { "Try again in ${duration(it)}." } ?: "Try again later.")
      "invalid_code" -> "That code didn't work. Check the code and try again."
      "code_expired" -> "That took too long. Try again."
      "mfa_expired" -> "That took too long. Sign in again."
      "invalid_grant" -> "You were signed out. Sign in again."
      "weak_password" -> e.details?.get("message")?.jsonPrimitive?.content ?: "Choose a longer, less common password."
      else -> when {
        e.status == 401 -> "Wrong username or password."
        e.status == 403 -> "Not allowed: ${e.message}"
        e.status == 429 -> "Too many attempts. Try again later."
        e.status >= 500 -> "The sign-in server has a problem (${e.status}). Try again in a moment."
        else -> e.message ?: "Sign-in failed (${e.status})."
      }
    }
    is IOException -> "Couldn't reach the server. Check your connection."
    else -> e.message ?: "Something went wrong."
  }

  fun retryAfterSeconds(e: ApiException): Long? = e.details?.get("retryAfter")?.jsonPrimitive?.longOrNull

  /** 45 → "45 seconds", 61 → "2 minutes", 3600 → "60 minutes". */
  fun duration(seconds: Long): String = when {
    seconds <= 1 -> "a second"
    seconds < 60 -> "$seconds seconds"
    else -> ((seconds + 59) / 60).let { if (it == 1L) "a minute" else "$it minutes" }
  }
}

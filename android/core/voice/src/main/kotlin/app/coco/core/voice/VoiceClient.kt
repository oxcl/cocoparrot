package app.coco.core.voice

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable

/** Who writes down a whole recording: the person's server. */
interface CloudVoice {
  /** Whether it does that at all. Throws when it can't be reached. */
  suspend fun isOn(): Boolean

  suspend fun write(wav: ByteArray): String
}

/**
 * The product server's voice route (docs/ai/API.md; each product mounts it behind its own sign-in): messenger `v1/transcribe`, mail
 * `api/transcribe`, the others `transcribe`. What answers it is set in Coco Cloud.
 */
class VoiceClient(private val http: HttpClient, private val path: String) : CloudVoice {
  @Serializable private data class Status(val on: Boolean)
  @Serializable private data class Written(val text: String)

  override suspend fun isOn(): Boolean = http.get(path).body<Status>().on

  override suspend fun write(wav: ByteArray): String = http.post(path) {
    contentType(ContentType.parse("audio/wav"))
    // The server says nothing until the model is done.
    timeout {
      requestTimeoutMillis = TIMEOUT_MS
      socketTimeoutMillis = TIMEOUT_MS
    }
    setBody(wav)
  }.body<Written>().text.trim()

  private companion object { const val TIMEOUT_MS = 120_000L }
}

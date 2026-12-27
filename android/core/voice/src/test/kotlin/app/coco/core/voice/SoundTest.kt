package app.coco.core.voice

import app.coco.core.network.CocoHttp
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTest {
  @Test fun aRecordingIsAWavFile() {
    val wav = wavOf(listOf(shortArrayOf(1, -2), shortArrayOf(300)))
    val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(50, wav.size)
    assertEquals("RIFF", String(wav, 0, 4))
    assertEquals(42, b.getInt(4))
    assertEquals(16_000, b.getInt(24))
    assertEquals(6, b.getInt(40))
    assertEquals(listOf<Short>(1, -2, 300), List(3) { b.getShort(44 + it * 2) })
  }

  @Test fun loudnessGoesFromSilenceToSpeakingUp() {
    assertEquals(0f, loudness(ShortArray(100)), 0f)
    assertEquals(1f, loudness(ShortArray(100) { 20_000 }), 0f)
    val quiet = loudness(ShortArray(100) { 500 })
    val normal = loudness(ShortArray(100) { 3_000 })
    assertTrue(quiet > 0f && normal > quiet && normal < 1f)
  }

  @Test fun theServerGetsTheRecordingAsItIs() = runTest {
    val types = mutableListOf<String>()
    var sent = ByteArray(0)
    val engine = MockEngine { req ->
      assertEquals("/api/v1/transcribe", req.url.encodedPath)
      if (req.method == HttpMethod.Post) {
        types += req.body.contentType.toString()
        sent = req.body.toByteArray()
      }
      respond(if (req.method == HttpMethod.Get) """{"on":true}""" else """{"text":" Hello. "}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }
    val voice = VoiceClient(CocoHttp.client(baseUrl = { "https://example.test/api/v1/" }, engine = engine, auth = null), "transcribe")
    assertTrue(voice.isOn())
    assertEquals("Hello.", voice.write(byteArrayOf(1, 2, 3)))
    assertEquals(listOf("audio/wav"), types)
    assertArrayEquals(byteArrayOf(1, 2, 3), sent)
  }
}

package app.coco.core.push

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.ApiException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PushRegistrarTest {
  private val kv = MemoryKeyValueStore()
  private val sent = mutableListOf<PushRegistration>()
  private var now: PushRegistration? = PushRegistration("fcm", "tok-1")

  private fun registrar() = PushRegistrar(kv) { now }
  private suspend fun PushRegistrar.send(force: Boolean = false) = sync(force) { sent += it; listOf("socket", "fcm") }

  @Test fun firstSync_sendsTheRegistration_andRemembersIt() = runTest {
    assertTrue(registrar().send())
    assertEquals(listOf(now), sent)
    assertEquals(ServerPush(now, listOf("socket", "fcm")), registrar().server.value)
  }

  @Test fun unchanged_isNotSentAgain_unlessForced() = runTest {
    registrar().send()
    assertTrue(registrar().send())
    assertEquals(1, sent.size)
    // After signing in or at app start the server must hear it even if it's the same.
    assertTrue(registrar().send(force = true))
    assertEquals(2, sent.size)
  }

  @Test fun aNewTokenOrTransport_isSent() = runTest {
    registrar().send()
    now = PushRegistration("fcm", "tok-2")
    registrar().send()
    now = PushRegistration("socket")
    registrar().send()
    assertEquals(listOf("tok-1", "tok-2", null), sent.map { it.token })
    assertEquals(now, registrar().server.value.has)
  }

  @Test fun nothingToSend_sendsNothing() = runTest {
    now = null
    assertFalse(registrar().send(force = true))
    assertTrue(sent.isEmpty())
    assertNull(registrar().server.value.has)
  }

  @Test fun aFailure_keepsWhatTheServerHad_soTheNextSyncRetries() = runTest {
    registrar().send()
    now = PushRegistration("socket")
    try {
      registrar().sync { throw java.io.IOException("offline") }
      fail("expected the error")
    } catch (_: java.io.IOException) {
    }
    assertEquals(PushRegistration("fcm", "tok-1"), registrar().server.value.has)
    assertTrue(registrar().send())
    assertEquals(now, registrar().server.value.has)
  }

  @Test fun aServerThatCantDeliverIt_saysWhatItCan_andKeepsWhatItHad() = runTest {
    now = PushRegistration("socket")
    registrar().send()
    now = PushRegistration("fcm", "tok-1")
    val refusal = ApiException.from(409, """{"error":"push_unsupported","pushTransports":["socket"]}""")
    assertFalse(registrar().sync { throw refusal })
    assertEquals(ServerPush(PushRegistration("socket"), listOf("socket")), registrar().server.value)
  }

  @Test fun forget_makesTheNextSyncSendAgain() = runTest {
    registrar().apply { send(); forget() }
    assertEquals(ServerPush(), registrar().server.value)
    registrar().send()
    assertEquals(2, sent.size)
  }
}

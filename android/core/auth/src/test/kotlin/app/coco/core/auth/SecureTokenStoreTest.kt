package app.coco.core.auth

import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class SecureTokenStoreTest {
  private val session = StoredSession("acc-secret", "ref-secret", 123L, "s1", ANN)

  @Test fun session_roundTrips_andIsNeverStoredInPlaintext() {
    val kv = MemoryKeyValueStore()
    newStore(kv).session = session
    val raw = kv.getString("session")!!
    assertFalse(raw.contains("acc-secret")); assertFalse(raw.contains("ref-secret")); assertFalse(raw.contains("ann"))
    assertEquals(session, newStore(kv).session) // a fresh instance reads it back
  }

  @Test fun clearSession_forgetsTokens_butKeepsServerUrls() {
    val kv = MemoryKeyValueStore()
    val store = newStore(kv)
    store.session = session
    store.servers = ServerUrls("https://auth.example.com", "https://mail.example.com")
    store.clearSession()
    assertNull(store.session)
    assertNull(newStore(kv).session)
    assertEquals("https://mail.example.com", newStore(kv).servers.serverUrl)
  }

  @Test fun withoutServers_thereAreNone_untilTheyAreSet() {
    val kv = MemoryKeyValueStore()
    assertFalse(SecureTokenStore(kv, FakeCipher()).servers.isComplete)
    SecureTokenStore(kv, FakeCipher()).servers = URLS
    assertEquals(URLS, SecureTokenStore(kv, FakeCipher()).servers)
  }

  @Test fun undecryptableBlob_countsAsSignedOut_andIsRemoved() {
    val kv = MemoryKeyValueStore()
    kv.putString("session", java.util.Base64.getEncoder().encodeToString("restored from another phone".toByteArray()))
    val store = newStore(kv)
    assertNull(store.session)
    assertNull(kv.getString("session"))
  }

  @Test fun reload_seesWhatAnotherInstanceWrote() {
    val kv = MemoryKeyValueStore()
    val a = newStore(kv)
    a.session = session
    newStore(kv).session = session.copy(accessToken = "newer", refreshToken = "r2")
    assertEquals("acc-secret", a.session!!.accessToken) // cached
    assertEquals("newer", a.reload()!!.accessToken)
  }

  @Test fun aesGcm_roundTrips_usesAFreshIvEachTime_andDetectsTampering() {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val cipher = AesGcmTokenCipher { key }
    val plain = "tokens".toByteArray()
    val a = cipher.encrypt(plain)
    val b = cipher.encrypt(plain)
    assertFalse(a.contentEquals(b))
    assertTrue(cipher.decrypt(a).contentEquals(plain))
    val tampered = a.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
    try {
      cipher.decrypt(tampered)
      throw AssertionError("tampering went unnoticed")
    } catch (_: AEADBadTagException) {
    }
    val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    try {
      AesGcmTokenCipher { otherKey }.decrypt(a)
      throw AssertionError("another key decrypted it")
    } catch (_: AEADBadTagException) {
    }
  }

  @Test fun storeWithRealAesGcm_works() {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val kv = MemoryKeyValueStore()
    SecureTokenStore(kv, AesGcmTokenCipher { key }).session = session
    assertEquals(session, SecureTokenStore(kv, AesGcmTokenCipher { key }).session)
  }
}

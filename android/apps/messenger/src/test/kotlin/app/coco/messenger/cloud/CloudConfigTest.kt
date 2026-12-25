package app.coco.messenger.cloud

import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigTest {
  @Test
  fun registration_isTheDeviceId_andStartsAFullUpload() {
    val kv = MemoryKeyValueStore()
    val config = CloudConfig(kv)
    config.lastUploadedId = 99
    assertFalse(config.isRegistered)
    config.saveRegistration("d1")
    assertTrue(config.isRegistered)
    assertEquals("d1", config.deviceId)
    assertEquals(0L, config.lastUploadedId)
  }

  @Test
  fun clearRegistration_forgetsTheDevice() {
    val config = CloudConfig(MemoryKeyValueStore())
    config.saveRegistration("d0")
    config.ownLinesJson = "[]"
    config.lastUploadedId = 42
    config.clearRegistration()
    assertFalse(config.isRegistered)
    assertNull(config.ownLinesJson)
    assertEquals(0L, config.lastUploadedId)
  }

  @Test
  fun outboxHandled_remembersTheLast200() {
    val config = CloudConfig(MemoryKeyValueStore())
    repeat(250) { config.markOutboxHandled("o$it") }
    assertFalse(config.outboxHandled("o0"))
    assertTrue(config.outboxHandled("o249"))
    assertTrue(config.outboxHandled("o50"))
  }
}

package app.coco.cloud

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun thisBuild_hasGooglesPush() {
    assertEquals(listOf("fcm"), PushTransport.discover().map { it.id })
  }
}

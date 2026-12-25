package app.coco.push

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun thisBuild_hasGooglesPush_andTheOwnersServer() {
    assertEquals(listOf("fcm"), PushTransport.discover().map { it.id })
    assertEquals("https://push.cocoparrot.com", BuildConfig.DEFAULT_SERVER_URL)
  }
}

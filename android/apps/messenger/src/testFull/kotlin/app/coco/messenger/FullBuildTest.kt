package app.coco.messenger

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the "full" flavor is made of. */
class FullBuildTest {
  @Test fun googlePushIsFound_andTheServersAreTheOwners() {
    assertEquals(listOf("fcm", "unified"), PushTransport.discover().map { it.id })
    assertEquals("https://messenger.cocoparrot.com", BuildConfig.DEFAULT_SERVER_URL)
  }
}

package app.coco.jobs

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theOwnersBuild_hasGooglePush_andItsOwnServers() {
    assertEquals(listOf("fcm", "unified"), PushTransport.discover().map { it.id })
    assertEquals("https://jobs.cocoparrot.com", BuildConfig.DEFAULT_SERVER_URL)
    assertEquals("https://auth.cocoparrot.com", BuildConfig.DEFAULT_AUTH_URL)
    assertEquals("https://github.com/oxcl/cocoparrot/releases/download/calendar/coco-calendar.apk", BuildConfig.CALENDAR_DOWNLOAD)
  }
}

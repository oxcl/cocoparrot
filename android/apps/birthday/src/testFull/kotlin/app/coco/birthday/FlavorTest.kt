package app.coco.birthday

import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theOwnersBuild_hasItsOwnServers_andWhereCalendarIs() {
    assertEquals("https://birthday.cocoparrot.com", BuildConfig.DEFAULT_SERVER_URL)
    assertEquals("https://auth.cocoparrot.com", BuildConfig.DEFAULT_AUTH_URL)
    assertEquals("https://github.com/oxcl/cocoparrot/releases/download/calendar/coco-calendar.apk", BuildConfig.CALENDAR_DOWNLOAD)
  }
}

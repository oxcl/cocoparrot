package app.coco.birthday

import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theFreeBuild_hasNoServer() {
    assertEquals(listOf("", "", ""), listOf(BuildConfig.DEFAULT_SERVER_URL, BuildConfig.DEFAULT_AUTH_URL, BuildConfig.CALENDAR_DOWNLOAD))
  }
}

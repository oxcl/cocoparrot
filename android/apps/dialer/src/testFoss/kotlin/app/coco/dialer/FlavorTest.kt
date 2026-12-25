package app.coco.dialer

import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theFreeBuild_hasNoServer() {
    assertEquals("", BuildConfig.DEFAULT_SERVER_URL)
    assertEquals("", BuildConfig.DEFAULT_AUTH_URL)
  }
}

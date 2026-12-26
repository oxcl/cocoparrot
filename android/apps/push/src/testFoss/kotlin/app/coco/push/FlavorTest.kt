package app.coco.push

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theFreeBuild_hasNoGoogleCode_andNoServer() {
    assertEquals(emptyList<String>(), PushTransport.discover().map { it.id })
    assertEquals(listOf("", ""), listOf(BuildConfig.DEFAULT_SERVER_URL, BuildConfig.DEFAULT_AUTH_URL))
  }
}

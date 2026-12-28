package app.coco.cloud

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorTest {
  @Test fun theFreeBuild_hasNoGoogleCode() {
    assertEquals(emptyList<String>(), PushTransport.discover().map { it.id })
  }
}

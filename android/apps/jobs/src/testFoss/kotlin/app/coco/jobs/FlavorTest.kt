package app.coco.jobs

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FlavorTest {
  @Test fun theFreeBuild_hasNoPush_noServer_andNoGoogleCode() {
    assertTrue(PushTransport.discover().isEmpty())
    assertEquals("", BuildConfig.DEFAULT_SERVER_URL)
    assertEquals("", BuildConfig.DEFAULT_AUTH_URL)
    for (name in listOf("com.google.firebase.FirebaseApp", "com.google.android.gms.common.GoogleApiAvailability")) {
      try {
        Class.forName(name)
        fail("$name is in the build")
      } catch (_: ClassNotFoundException) {
      }
    }
  }
}

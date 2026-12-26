package app.coco.messenger

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What the "foss" flavor is made of. */
class FossBuildTest {
  @Test fun noGoogleCode_andNoServers() {
    assertEquals(listOf("unified"), PushTransport.discover().map { it.id })
    for (name in listOf("com.google.firebase.FirebaseApp", "com.google.android.gms.common.GoogleApiAvailabilityLight")) {
      assertThrows(name, ClassNotFoundException::class.java) { Class.forName(name) }
    }
    assertEquals("", BuildConfig.DEFAULT_AUTH_URL)
    assertEquals("", BuildConfig.DEFAULT_SERVER_URL)
  }
}

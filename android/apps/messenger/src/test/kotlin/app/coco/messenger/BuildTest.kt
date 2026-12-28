package app.coco.messenger

import app.coco.core.push.PushTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What the app is made of. */
class BuildTest {
  @Test fun pushComesThroughCocoCloud_andThereIsNoGoogleCode() {
    assertEquals(listOf("unified"), PushTransport.discover().map { it.id })
    for (name in listOf("com.google.firebase.FirebaseApp", "com.google.android.gms.common.GoogleApiAvailabilityLight")) {
      assertThrows(name, ClassNotFoundException::class.java) { Class.forName(name) }
    }
  }
}

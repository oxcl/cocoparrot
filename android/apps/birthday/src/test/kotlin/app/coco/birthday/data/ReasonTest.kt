package app.coco.birthday.data

import app.coco.core.network.ApiException
import org.junit.Assert.assertEquals
import org.junit.Test

class ReasonTest {
  @Test fun failuresReadLikeWords() {
    assertEquals("Couldn't reach b.test. Check your connection.", java.net.ConnectException("failed to connect to b.test/1.2.3.4 (port 443)").reason("https://b.test/"))
    assertEquals("That contact is already added", ApiException(409, "That contact is already added", "That contact is already added").reason("https://b.test"))
  }
}

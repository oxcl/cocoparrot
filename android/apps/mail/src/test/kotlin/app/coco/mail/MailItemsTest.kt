package app.coco.mail

import app.coco.core.items.CocoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MailItemsTest {
  private fun item(id: String) = CocoItem(app = MAIL_APP, id = id, container = "3", thread = "3:t", date = 1)

  @Test fun aMailItemsId_isAccountAndMessage() {
    assertEquals(MailRef(3, "18c2f0a"), MailRef.of(item("3:18c2f0a")))
    // IMAP-style message ids may contain colons themselves.
    assertEquals(MailRef(12, "INBOX:4711"), MailRef.of(item("12:INBOX:4711")))
    assertNull(MailRef.of(item("x:1")))
    assertNull(MailRef.of(item("3:")))
    assertNull(MailRef.of(item("3")))
  }
}

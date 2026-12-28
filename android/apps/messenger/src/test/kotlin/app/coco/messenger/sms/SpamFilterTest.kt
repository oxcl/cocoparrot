package app.coco.messenger.sms

import app.coco.core.store.JdbcSqlDb
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpamFilterTest {
  private fun text(id: Long, type: Int = 1, address: String = "+1 555 0100", body: String = "Hi") =
    SmsMessage(id = id, threadId = 1, address = address, body = body, date = id, type = type, read = false, subId = 1)

  private fun asks(m: SmsMessage, isContact: Boolean = false, isTrusted: Boolean = false, chat: List<SmsMessage> = listOf(m)) =
    SpamFilter.isStranger(m, isContact, isTrusted, chat)

  @Test fun onlyTextsOfStrangersAreAskedAbout() {
    val new = text(3)
    assertTrue(asks(new))
    assertTrue(asks(new, chat = listOf(text(1), new))) // written before, never answered
    assertFalse(asks(new, isContact = true))
    assertFalse(asks(new, isTrusted = true))
    assertFalse(asks(new, chat = listOf(text(1), text(2, type = 2), new)))
    assertFalse(asks(text(3, body = " "))) // only a picture
    assertFalse(asks(text(3, address = "+1 555 0100, +1 555 0101")))
  }

  @Test fun blockedNumbersAndWordsGoToSpam_butNoWordOfAContact() {
    val blocked = listOf(Blocked("5550100", "+1 555 0100", word = false), Blocked("casino", "Casino", word = true))
    fun isBlocked(m: SmsMessage, contact: Boolean = false) = SpamFilter.isBlocked(m, blocked) { contact }
    val key = addressKey("+1 555 0100")
    assertTrue(SpamFilter.isBlocked(text(1), listOf(Blocked(key, "", word = false))) { true })
    val other = "+1 555 0199"
    assertTrue(isBlocked(text(1, address = other, body = "The best CASINO in town")))
    assertFalse(isBlocked(text(1, address = other, body = "The best CASINO in town"), contact = true))
    assertFalse(isBlocked(text(1, address = other)))
  }

  @Test fun whoWasTakenOutOfSpamIsTrusted_untilReportedAgain() {
    val db = JdbcSqlDb(PhoneState.SCHEMA)
    val state = PhoneState(db)
    repeat(2) { state.trust("5550100", true) }
    assertEquals(listOf(true, false), listOf(PhoneState(db).trusts("5550100"), state.trusts("5550101")))
    state.trust("5550100", false)
    assertFalse(state.trusts("5550100"))
    db.close()
  }
}

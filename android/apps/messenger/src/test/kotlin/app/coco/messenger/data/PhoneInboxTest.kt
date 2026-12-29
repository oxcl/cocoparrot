package app.coco.messenger.data

import app.coco.core.store.JdbcSqlDb
import app.coco.messenger.cloud.SimLine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone without an account: what is done with its SMS, on a real SQLite, and the lists made of it. */
class PhoneInboxTest {
  private val db = JdbcSqlDb(PhoneState.SCHEMA)
  private val state = PhoneState(db)
  private val sms = ArrayList<SmsMessage>()

  @After fun close() = db.close()

  private fun sms(id: Long, address: String, date: Long, body: String = "m$id", type: Int = 1, read: Boolean = true) =
    SmsMessage(id, 1, address, body, date, type, read).also { sms += it }

  private fun inbox() = PhoneInbox(sms.sortedByDescending { it.date }, state.marks(), state.hidden(), state.drafts())
  private fun ids(view: String) = inbox().list(view).items.map { it.addressKey }
  private fun unread(view: String) = inbox().views().unreadOf(view)

  @Test fun conversationsAreNewestFirst_withTheirUnreadCount() {
    sms(1, "+1 (555) 111-1111", 10, read = false)
    sms(2, "5551111111", 20, read = false)
    sms(3, "Bank", 30)
    sms(4, "5551111111", 40, type = 2)
    assertEquals(listOf("5551111111", "bank"), ids("inbox"))
    val first = inbox().list("inbox").items.first()
    assertEquals(2, first.unread)
    assertTrue(first.fromMe)
    assertEquals("0:5551111111", first.id)
    assertEquals(1, unread("inbox"))
    assertEquals(listOf("5551111111"), ids("unread"))
    assertEquals(listOf("5551111111"), ids("sent"))
  }

  @Test fun aConversationSaysWhetherTheLastMessageWentOut() {
    listOf("100" to 1, "200" to 2, "300" to 5, "400" to 4, "500" to 6).forEachIndexed { i, (who, type) -> sms(i + 1L, who, 50L - i, type = type) }
    assertEquals(listOf("received", "sent", "failed", "sending", "sending"), inbox().list("inbox").items.map { it.status })
    sms += SmsMessage(6, 1, "600", "m6", 60, 2, true, delivered = true)
    assertEquals("delivered", inbox().list("inbox").items.first().status)
  }

  @Test fun eachSimCardIsAView_andWhatHasNoneIsTheFirstOnes() {
    fun through(id: Long, address: String, sim: Int, read: Boolean = true) { sms += SmsMessage(id, 1, address, "m$id", id, 1, read, subId = sim) }
    through(1, "100", sim = 7)
    through(2, "200", sim = 8, read = false)
    through(3, "300", sim = -1)
    through(4, "100", sim = 8)
    val sims = listOf(SimLine(8, slot = 1), SimLine(7, slot = 0, number = "+100"))
    val lines = inbox().views(sims).groups.first { it.id == "lines" }.views
    assertEquals(listOf("+100", "SIM 2"), lines.map { it.name })
    assertEquals(listOf(0, 1), lines.map { it.unread })
    assertEquals(listOf("m1"), inbox().list("sim:7", sims.reversed()).items.filter { it.addressKey == "100" }.map { it.snippet })
    assertEquals(listOf("300", "100"), inbox().list("sim:7", sims.reversed()).items.map { it.addressKey })
    assertEquals(listOf("100", "200"), inbox().list("sim:8", sims.reversed()).items.map { it.addressKey })
  }

  @Test fun pinnedComeFirst_inTheOrderTheyWerePinned() {
    sms(1, "100", 10); sms(2, "200", 20); sms(3, "300", 30)
    state.setMarks("100", Marks(pinnedAt = 5))
    state.setMarks("200", Marks(pinnedAt = 4, starred = true))
    assertEquals(listOf("200", "100", "300"), ids("inbox"))
    assertEquals(listOf("300", "200", "100"), ids("all"))
    assertEquals(listOf("200"), ids("starred"))
    state.setMarks("200", Marks())
    assertEquals(setOf("100"), state.marks().keys)
  }

  @Test fun anArchivedConversationComesBackWithANewMessage() {
    sms(1, "100", 10)
    state.setMarks("100", Marks(archivedAt = 10))
    assertEquals(emptyList<String>(), ids("inbox"))
    assertEquals(listOf("100"), ids("archive"))
    sms(2, "100", 11, type = 2) // one's own doesn't
    assertEquals(emptyList<String>(), ids("inbox"))
    sms(3, "100", 12)
    assertEquals(listOf("100"), ids("inbox"))
    assertEquals(emptyList<String>(), ids("archive"))
  }

  @Test fun spamAndTrashHoldWhatWasThere_andGiveItBack() {
    val a = sms(1, "100", 10, read = false)
    val b = sms(2, "200", 20)
    state.hide(listOf(a), spam = true)
    state.hide(listOf(b), trashed = true)
    assertEquals(emptyList<String>(), ids("inbox"))
    assertEquals(0, unread("inbox"))
    assertEquals(listOf("100"), ids("spam"))
    assertEquals(listOf("200"), ids("trash"))
    assertEquals(listOf("local:2"), inbox().chat("200", "200", trash = true, "local").messages.map { it.id })
    assertEquals(emptyList<String>(), inbox().chat("200", "200", trash = false, "local").messages.map { it.id })
    sms(3, "100", 30) // a later message is not spam
    assertEquals(listOf("100"), ids("inbox"))
    state.hide(listOf(b), trashed = false)
    assertEquals(listOf("100", "200"), ids("inbox"))
    assertEquals(setOf(1L), state.hidden().keys)
  }

  @Test fun anSmsThatGotTheRowOfADeletedOne_isNotHidden() {
    state.hide(listOf(SmsMessage(1, 1, "100", "old", 10, 1, true)), trashed = true)
    sms(1, "100", 50, "new")
    assertEquals(listOf("100"), ids("inbox"))
    assertEquals(emptyList<String>(), ids("trash"))
  }

  @Test fun draftsAreAList_andShowOnTheirConversation() {
    sms(1, "100", 10)
    state.setDraft("100", "100", "see you", 20)
    state.setDraft("900", "900", "hello", 30)
    assertEquals(listOf("900", "100"), ids("drafts"))
    assertEquals("see you", inbox().list("inbox").items.single().draft)
    assertEquals("hello", inbox().chat("900", "900", trash = false, "local").conversation.draft)
    state.setDraft("100", "100", " ", 40)
    assertNull(state.draft("100"))
  }

  @Test fun aChangeTakesThePlaceOfTheEarlierOne_butNoTextDoes() {
    state.changed(5, "100", "100", Field.Starred, "true", 1)
    val first = state.changes.value.single()
    state.changed(5, "100", "100", Field.Starred, "false", 2)
    state.changed(5, "100", "100", Field.Send, "one", 3, "a")
    state.changed(5, "100", "100", Field.Send, "two", 4, "b")
    assertEquals(listOf("false", "one", "two"), state.changes.value.map { it.value })
    state.done(first) // was being sent while it changed again: the new one stays
    assertEquals(3, state.changes.value.size)
    state.done(state.changes.value.first())
    assertEquals(listOf("one", "two"), state.changes.value.map { it.value })
    assertEquals("kept over a restart", state.changes.value, PhoneState(db).changes.value)
  }

  @Test fun signedOut_whatIsThePhonesOwnGoesToTheNextAccount_andNothingElse() {
    state.setMarks("100", Marks(starred = true, archivedAt = 10))
    state.setDraft("900", "900", "hello", 30)
    state.hide(listOf(sms(1, "200", 5)), trashed = true, told = true)
    state.changed(5, "300", "300", Field.Send, "through another phone", 3, "a")
    assertTrue(state.untoldHidden().isEmpty())
    state.release()
    assertEquals(setOf(Field.Starred to "100", Field.Archived to "100", Field.Draft to "900"), state.changes.value.map { it.field to it.key }.toSet())
    assertTrue(state.changes.value.all { it.line == PHONE })
    assertEquals(listOf(1L), state.untoldHidden().map { it.id })
  }

  @Test fun removed_theMarksGo_butTrashStaysTrash() {
    state.setMarks("100", Marks(starred = true))
    state.hide(listOf(sms(1, "200", 5)), trashed = true)
    assertFalse(state.isEmpty())
    state.clear()
    assertEquals(emptyMap<String, Marks>(), state.marks())
    assertEquals(emptyList<Change>(), state.changes.value)
    assertEquals(listOf("200"), ids("trash"))
  }
}

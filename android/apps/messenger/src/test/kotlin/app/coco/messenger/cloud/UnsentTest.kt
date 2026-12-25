package app.coco.messenger.cloud

import app.coco.messenger.data.Change
import app.coco.messenger.data.Field
import app.coco.messenger.data.PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The server's lists and chats with what was done here and it hasn't heard. */
class UnsentTest {
  private fun item(key: String, date: Long, unread: Int = 0, pinned: Boolean = false, starred: Boolean = false) = ConversationItem(
    "5:$key", 5, "SIM", key, key, "m", false, date, unread, starred, pinned, archived = false,
  )

  private var seq = 0L
  private fun change(key: String, field: Field, value: String, line: Int = 5, at: Long = 100) = Change(++seq, line, key, key, field, value, at, if (field == Field.Send) "c$seq" else "")

  private val items = listOf(item("1", 50, unread = 2, pinned = true), item("2", 40, starred = true), item("3", 30))
  private fun ids(view: String, vararg c: Change) = ConversationList(view, items, false).with(c.toList()).items.map { it.addressKey }

  @Test fun whatWasMovedLeavesTheList() {
    assertEquals(listOf("1", "3"), ids("inbox", change("2", Field.Archived, "true")))
    assertEquals(listOf("1", "2", "3"), ids("all", change("2", Field.Archived, "true")))
    assertEquals(listOf("1", "3"), ids("starred", change("2", Field.Starred, "false")))
    assertEquals(listOf("2", "3"), ids("inbox", change("1", Field.Trashed, "true")))
    assertEquals(listOf("2", "3"), ids("spam", change("1", Field.Spam, "false")))
  }

  @Test fun aMessageThatCameAfterADelete_isNotCovered() =
    assertEquals(listOf("1", "2", "3"), ids("inbox", change("1", Field.Trashed, "true", at = 45)))

  @Test fun pinnedGoUp_andBackToTheirDay() {
    assertEquals(listOf("1", "3", "2"), ids("inbox", change("3", Field.Pinned, "true")))
    assertEquals(listOf("2", "1", "3").sorted(), ids("inbox", change("1", Field.Pinned, "false")).sorted())
  }

  @Test fun readUpToATime() {
    fun unread(c: Change) = ConversationList("inbox", items, false).with(listOf(c)).items.first { it.addressKey == c.key }.unread
    assertEquals(0, unread(change("1", Field.Read, "50")))
    assertEquals("something newer came", 2, unread(change("1", Field.Read, "49")))
    assertEquals(1, unread(change("2", Field.Read, "false")))
  }

  @Test fun drafts() {
    val list = ConversationList("drafts", listOf(item("1", 50).copy(snippet = "old", draft = "old", draftId = "d")), false)
    assertEquals(listOf("new"), list.with(listOf(change("1", Field.Draft, "new"))).items.map { it.snippet })
    assertEquals(listOf("9", "1"), list.with(listOf(change("9", Field.Draft, "hi"))).items.map { it.addressKey })
    assertEquals(emptyList<String>(), list.with(listOf(change("1", Field.Draft, ""))).items.map { it.addressKey })
    assertEquals("moving its conversation leaves a draft", 1, list.with(listOf(change("1", Field.Trashed, "true"))).items.size)
  }

  @Test fun thePhonesOwn_andOtherLines_areLeftAlone() {
    assertEquals(listOf("1", "2", "3"), ids("inbox", change("1", Field.Trashed, "true", line = PHONE), change("1", Field.Trashed, "true", line = 6)))
  }

  @Test fun aChatShowsTheTextThatWaits_once() {
    val info = ConversationInfo("5:1", 5, "SIM", true, true, true, "1", "1", 1, 0, false, false, false, draft = "typed")
    val chat = ThreadResponse(info, listOf(CloudMessage("d:1", 50, "m", 1, false, "received", spam = false, trashed = false)), emptyList(), false)
    val send = change("1", Field.Send, "later")
    val with = chat.with(listOf(send, change("1", Field.Draft, ""), change("1", Field.Starred, "true"), change("1", Field.Read, "50")))
    assertEquals(listOf("later"), with.pending.map { it.body })
    assertNull(with.conversation.draft)
    assertEquals(true, with.conversation.starred)
    assertEquals(0, with.conversation.unread)
    assertEquals(with.pending, with.with(listOf(send)).pending)
  }
}

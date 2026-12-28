package app.coco.core.push

import android.app.PendingIntent
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CocoNotifierTest {
  private val mail = CocoItem(app = "mail", id = "3:abc", container = "3", thread = "3:t1", date = 1, who = "\"Ann\" <ann@x.org>", title = "Lunch?", snippet = "At noon")

  @Test fun buttons_areReplyMarkReadPeek() {
    assertEquals(listOf(ItemAction.Reply, ItemAction.MarkRead, ItemAction.Peek), CocoNotifier.buttons(mail))
    assertEquals(listOf(ItemAction.MarkRead, ItemAction.Peek), CocoNotifier.buttons(mail, canReply = false))
  }

  @Test fun aOneTimeCode_putsCopyCodeInRepliesPlace() {
    val inTitle = mail.copy(title = "Your sign-in code: 482 193", snippet = "")
    val inText = mail.copy(snippet = "Use 739204 as your verification code")
    for (item in listOf(inTitle, inText)) assertEquals(listOf(ItemAction.CopyCode, ItemAction.MarkRead, ItemAction.Peek), CocoNotifier.buttons(item))
    // Where the person doesn't want it, it is a message as any other.
    assertEquals(listOf(ItemAction.Reply, ItemAction.MarkRead, ItemAction.Peek), CocoNotifier.buttons(inText, copyCode = false))
  }

  @Test fun anUpdate_changesOnlyTheMessageItIsAbout() {
    val newer = mail.copy(id = "3:def", date = 2)
    fun updateOf(newest: CocoItem?, failed: Boolean = false, chat: Boolean = false) = CocoNotifier.updateOf(newest, failed, mail, chat)
    assertEquals(CocoNotifier.Update.Replace, updateOf(mail))
    // Two quick mails in one thread: the first one's late translation must not take the second one's place.
    assertEquals(CocoNotifier.Update.Drop, updateOf(newer))
    // A chat shows both, so the older line is translated where it stands.
    assertEquals(CocoNotifier.Update.Earlier, updateOf(newer, chat = true))
    // "Couldn't archive" stays.
    assertEquals(CocoNotifier.Update.Drop, updateOf(mail, failed = true))
    assertEquals(CocoNotifier.Update.Drop, updateOf(null))
  }

  @Test fun receiverActions_roundTripThroughTheIntentAction() {
    for (a in ItemAction.entries) assertEquals(a, CocoNotifier.actionOf(CocoNotifier.ACTION_PREFIX + a.name))
    assertNull(CocoNotifier.actionOf("app.coco.item.Nope"))
    assertNull(CocoNotifier.actionOf("MarkRead"))
    assertNull(CocoNotifier.actionOf(null))
  }

  @Test fun requestCode_isStablePerThreadAndButton() {
    assertEquals(CocoNotifier.requestCode("3:t1", "Reply"), CocoNotifier.requestCode("3:t1", "Reply"))
    // Each button of a notification and each thread gets its own PendingIntent.
    assertNotEquals(CocoNotifier.requestCode("3:t1", "Reply"), CocoNotifier.requestCode("3:t1", "MarkRead"))
    assertNotEquals(CocoNotifier.requestCode("3:t1", "Reply"), CocoNotifier.requestCode("3:t2", "Reply"))
  }

  @Test fun pendingIntents_areImmutableUnlessTheyCarryAnInlineReply() {
    assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, CocoNotifier.pendingIntentFlags(mutable = false))
    assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, CocoNotifier.pendingIntentFlags(mutable = true))
  }
}

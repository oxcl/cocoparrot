package app.coco.core.ui

import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import org.junit.Assert.assertEquals
import org.junit.Test

class PeekActionsTest {
  private val item = CocoItem(app = "sms", id = "d:1", container = "7", thread = "7:555", date = 1, who = "555", snippet = "See you at 5")
  private val withCode = item.copy(snippet = "Your code is 123456")

  @Test fun theDefaultBar_isTheSameForEveryApp_withCopyOnlyWhenThereIsACode() {
    assertEquals(
      listOf(ItemAction.MarkRead, ItemAction.Archive, ItemAction.Spam, ItemAction.Delete, ItemAction.Share, ItemAction.Open),
      PeekActions.visible(PeekActions.DEFAULT, item),
    )
    assertEquals(
      listOf(ItemAction.MarkRead, ItemAction.Archive, ItemAction.Spam, ItemAction.Delete, ItemAction.CopyCode, ItemAction.Share, ItemAction.Open),
      PeekActions.visible(PeekActions.DEFAULT, withCode),
    )
  }

  @Test fun replyAndPeek_areNotButtons_andDuplicatesGo() {
    assertEquals(
      listOf(ItemAction.Open, ItemAction.MarkRead),
      PeekActions.visible(listOf(ItemAction.Reply, ItemAction.Open, ItemAction.Peek, ItemAction.MarkRead, ItemAction.Open), item),
    )
  }

  @Test fun labels() {
    assertEquals(listOf("Read", "Archive", "Spam", "Delete", "Copy", "Share", "Open"), PeekActions.DEFAULT.map(PeekActions::label))
  }
}

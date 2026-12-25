package app.coco.core.push

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemActionRouterTest {
  private inner class FakeActions(private val failWith: Exception? = null) : ItemActions {
    val calls = mutableListOf<String>()
    override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) {
      calls += listOfNotNull(action.name, text).joinToString(":")
      effects.log += "server ${action.name}"
      failWith?.let { throw it }
    }
    override fun openIntent(context: Context, item: CocoItem) = Intent()
  }

  private class FakeEffects : ActionEffects {
    val log = mutableListOf<String>()
    override fun copy(code: String) { log += "copy $code" }
    override fun share(item: CocoItem) { log += "share ${item.id}" }
    override fun open(item: CocoItem) { log += "open ${item.id}" }
    override fun peek(item: CocoItem) { log += "peek ${item.id}" }
    override fun done(item: CocoItem, action: ItemAction) { log += "done ${action.name}" }
    override fun failed(item: CocoItem, action: ItemAction, error: Exception) { log += "failed ${action.name}: ${error.message}" }
  }

  private val item = CocoItem(app = "sms", id = "d:1", container = "7", thread = "7:555", date = 1, who = "555", snippet = "Hi there")
  private val codeItem = item.copy(snippet = "Your verification code is 482913")
  private val effects = FakeEffects()
  private val actions = FakeActions()
  private fun router(a: ItemActions = actions) = ItemActionRouter(ContextWrapper(null), a, effects)

  @Test fun serverActions_clearTheNotificationAtOnce_thenGoToTheApp() = runTest {
    for (a in listOf(ItemAction.MarkRead, ItemAction.Archive, ItemAction.Spam, ItemAction.Delete)) assertTrue(router().run(item, a))
    assertEquals(listOf("MarkRead", "Archive", "Spam", "Delete"), actions.calls)
    assertEquals(listOf("MarkRead", "Archive", "Spam", "Delete").flatMap { listOf("done $it", "server $it") }, effects.log)
  }

  @Test fun reply_carriesTheTrimmedText_needsSome_andIsDoneOnlyWhenSent() = runTest {
    assertTrue(router().run(item, ItemAction.Reply, "  on my way "))
    assertFalse(router().run(item, ItemAction.Reply, "   "))
    assertFalse(router().run(item, ItemAction.Reply, null))
    assertEquals(listOf("Reply:on my way"), actions.calls)
    assertEquals(listOf("server Reply", "done Reply"), effects.log)
  }

  @Test fun aFailure_isReported_andTheNotificationComesBack() = runTest {
    val failing = FakeActions(java.io.IOException("offline"))
    assertFalse(router(failing).run(item, ItemAction.Archive))
    assertEquals(listOf("Archive"), failing.calls)
    assertEquals(listOf("done Archive", "server Archive", "failed Archive: offline"), effects.log)
  }

  @Test fun phoneActions_neverReachTheApp() = runTest {
    assertTrue(router().run(codeItem, ItemAction.CopyCode))
    assertFalse(router().run(item, ItemAction.CopyCode)) // no code in the text
    assertTrue(router().run(item, ItemAction.Share))
    assertTrue(router().run(item, ItemAction.Open))
    assertTrue(router().run(item, ItemAction.Peek))
    assertTrue(actions.calls.isEmpty())
    assertEquals(listOf("copy 482913", "done CopyCode", "share d:1", "open d:1", "done Open", "peek d:1"), effects.log)
  }
}

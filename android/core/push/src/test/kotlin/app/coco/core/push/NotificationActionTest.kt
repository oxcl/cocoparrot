package app.coco.core.push

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A real notification and its real button, with a server that takes its time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationActionTest {
  private val context: Application get() = RuntimeEnvironment.getApplication()
  private val asked = CompletableDeferred<ItemAction>()
  private val answer = CompletableDeferred<Unit>()
  private val item = CocoItem(app = "slow", id = "1:a", container = "1", thread = "1:t", date = 1, who = "Ann", title = "Lunch?", snippet = "At noon")

  @Before fun install() {
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val actions = object : ItemActions {
      override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) {
        asked.complete(action)
        answer.await()
      }
      override fun openIntent(context: Context, item: CocoItem) = Intent(context, Activity::class.java)
    }
    CocoNotifier.install(context, ItemApp("slow", "Slow", "slow", "Slow", "New", android.R.drawable.ic_dialog_email, actions, Activity::class.java))
    CocoNotifier.show(context, item)
  }

  private fun text() = CocoNotifier.active(context).singleOrNull()?.notification?.extras?.getCharSequence("android.text")?.toString()

  private fun until(what: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!what() && System.nanoTime() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
    assertTrue(what())
  }

  private fun tapMarkRead() {
    val button = CocoNotifier.active(context).single().notification.actions.single { it.title == "Mark read" }
    button.actionIntent.send()
    ShadowLooper.idleMainLooper()
  }

  @Test fun markRead_takesTheNotificationAwayBeforeTheServerAnswers() {
    assertEquals("Lunch?", text())
    tapMarkRead()
    assertNull(text())
    until { asked.isCompleted }
    answer.complete(Unit)
    ShadowLooper.idleMainLooper()
    assertNull(text())
  }

  @Test fun aRefusal_bringsItBackSayingWhy() {
    tapMarkRead()
    assertNull(text())
    answer.completeExceptionally(IOException("offline"))
    until { text() == "Couldn't mark as read: offline" }
  }

  @Test fun aRefusal_neverTakesThePlaceOfANewerMessage() {
    tapMarkRead()
    CocoNotifier.show(context, item.copy(id = "1:b", date = 2, title = "Dinner?"))
    answer.completeExceptionally(IOException("offline"))
    until { org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == "Couldn't mark as read: offline" }
    assertEquals("Dinner?", text())
  }
}

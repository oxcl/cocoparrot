package app.coco.assistant

import android.app.Application
import android.app.KeyguardManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.data.Action
import app.coco.assistant.screen.Request
import app.coco.assistant.screen.Screen
import app.coco.assistant.screen.ScreenService
import app.coco.assistant.screen.isRisky
import app.coco.assistant.screen.isSearch
import app.coco.assistant.screen.read
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Reading and using an app that is made up of nodes, on a phone from before windows could be photographed one by one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val service = Robolectric.buildService(ScreenService::class.java).create().get()
  private val screen = Screen(app).apply { service.value = this@ScreenTest.service }
  private val pressed = mutableListOf<String>()
  private var whenPressed = {}

  private fun node(vararg children: AccessibilityNodeInfo, name: String = "android.view.View", at: Rect = Rect(0, 0, 1000, 100), set: AccessibilityNodeInfo.() -> Unit = {}): AccessibilityNodeInfo {
    @Suppress("DEPRECATION") val node = AccessibilityNodeInfo.obtain()
    node.className = name
    node.packageName = CHAT
    node.isVisibleToUser = true
    node.isEnabled = true
    node.setBoundsInScreen(at)
    node.set()
    children.forEach { shadowOf(node).addChild(it) }
    shadowOf(node).setOnPerformActionListener { action, given ->
      pressed += listOfNotNull(if (action == AccessibilityNodeInfo.ACTION_CLICK) "click" else if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) "write" else null, node.text ?: node.contentDescription ?: node.viewIdResourceName, given?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)).joinToString(" ")
      whenPressed()
      true
    }
    return node
  }

  private val row = node(node { text = "Sara" }, node { text = "See you there" }) { isClickable = true }
  private val field = node(name = "android.widget.EditText") { isEditable = true; text = "On my way"; hintText = "Message" }
  private val password = node(name = "android.widget.EditText") { isEditable = true; isPassword = true; text = "hunter2" }
  private val send = node(name = "android.widget.ImageView") { isClickable = true; viewIdResourceName = "$CHAT:id/btnSend" }
  private val hidden = node { text = "Secret"; isVisibleToUser = false }

  private fun show(id: Int = 1, root: AccessibilityNodeInfo = node(node { text = "Chats" }, row, field, password, send, hidden, at = Rect(0, 0, 1000, 2000))) {
    @Suppress("DEPRECATION") val window = AccessibilityWindowInfo.obtain()
    shadowOf(window).run {
      setId(id)
      setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      setActive(true)
      setRoot(root)
      setBoundsInScreen(Rect(0, 0, 1000, 2000))
    }
    shadowOf(service).setWindows(listOf(window))
  }

  /** Does it, and answers what the user is asked meanwhile. */
  private fun run(action: Action.OnScreen, allow: Boolean? = null): Pair<Phone.Outcome, Request?> {
    val outcome = CoroutineScope(Dispatchers.Main).async { screen.run(action) }
    var asked: Request? = null
    repeat(600) {
      ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
      screen.request.value?.let {
        asked = it
        if (allow != null) it.answer(allow)
      }
      @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
      if (outcome.isCompleted) return outcome.getCompleted() to asked
    }
    error("It never ends")
  }

  @Before fun open() = show()

  @Test fun `reads what is there, but no passwords and nothing hidden`() {
    assertEquals(
      """
      Chats
      [1] item "Sara, See you there"
      [2] field "On my way"
      [3] field "password"
      [4] picture "btn send"
      """.trimIndent(),
      read(service.windows.first().root, 1).text,
    )
    val (outcome) = run(Action.See(false))
    assertTrue(outcome.ok)
    assertTrue(outcome.text, outcome.text.startsWith("On the screen: $CHAT\nChats\n[1]"))
  }

  @Test fun `opens a chat without a question, and answers with the new screen`() {
    assertEquals("See the screen first", run(Action.Tap(1, long = false, confirm = "")).first.text)
    run(Action.See(false))
    val (outcome, asked) = run(Action.Tap(1, long = false, confirm = ""))
    assertTrue(outcome.text, outcome.ok)
    assertNull(asked)
    assertEquals(listOf("click"), pressed)
    assertTrue(outcome.text, "[5] item" in outcome.text) // new numbers: the old ones are over
    assertFalse(run(Action.Tap(1, long = false, confirm = "")).first.ok)

    // What was pressed closes the app: it is done all the same, and mustn't be done twice.
    whenPressed = { shadowOf(service).setWindows(emptyList()) }
    val (gone) = run(Action.Tap(5, long = false, confirm = ""))
    assertTrue(gone.text, gone.ok)
    assertTrue(gone.text, gone.text.startsWith("Done: tapped \"Sara, See you there\". What is on the screen now isn't known"))
  }

  @Test fun `asks before it sends, also when the model doesn't say so`() {
    run(Action.See(false))
    val (refused, asked) = run(Action.Tap(4, long = false, confirm = ""), allow = false)
    assertFalse(refused.ok)
    assertEquals("The user said no to this. Stop here", refused.text)
    assertEquals("Press \"btn send\" in $CHAT", asked!!.where)
    assertEquals("On my way", asked.written)
    assertEquals(emptyList<String>(), pressed)
    assertFalse(run(Action.Tap(4, long = false, confirm = "Send it")).first.ok) // nobody answers
    assertEquals(emptyList<String>(), pressed)

    val (done, second) = run(Action.Tap(4, long = false, confirm = "Send it"), allow = true)
    assertTrue(done.text, done.ok)
    assertEquals("Send it", second!!.what)
    assertEquals(listOf("click $CHAT:id/btnSend"), pressed)
  }

  @Test fun `writes into fields, but no passwords`() {
    run(Action.See(false))
    assertEquals("That is a password field: only the user writes there", run(Action.Type(3, "x", false, "")).first.text)
    val (outcome, asked) = run(Action.Type(2, "Hi", false, ""))
    assertTrue(outcome.text, outcome.ok)
    assertNull(asked)
    assertTrue(pressed.toString(), "write On my way Hi" in pressed)
    val next = Regex("""\[(\d+)] field "On""").find(outcome.text)!!.groupValues[1].toInt()
    assertEquals("Hi", run(Action.Type(next, "Hi", true, ""), allow = false).second!!.written) // Enter may send
  }

  @Test fun `does nothing on a locked phone, on another screen than the one it saw, or where rights are given`() {
    run(Action.See(false))
    show(id = 2)
    assertEquals("The screen has changed since. See it again", run(Action.Tap(1, long = false, confirm = "")).first.text)

    val allow = node { isClickable = true; text = "Allow"; packageName = "com.google.android.permissioncontroller" }
    show(id = 3, root = node(allow) { packageName = "com.google.android.permissioncontroller" })
    val number = Regex("""\[(\d+)]""").find(run(Action.See(false)).first.text)!!.groupValues[1].toInt()
    assertTrue(run(Action.Tap(number, long = false, confirm = ""), allow = true).first.text.startsWith("This is where apps"))

    shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    assertTrue(run(Action.See(false)).first.text.startsWith("The phone is locked"))
    assertEquals(emptyList<String>(), pressed)
  }

  @Test fun `knows the buttons that matter`() {
    for (risky in listOf("Send", "btn send", "Pay now", "Log out", "Delete chat", "ارسال", "پرداخت", "Ուղարկել")) assertTrue(risky, isRisky(risky))
    for (harmless in listOf("", "Sara", "Chats", "Sender", "Could you please send me the address", "Search", "Settings")) assertFalse(harmless, isRisky(harmless))
    assertTrue(isSearch("Search chats"))
    assertTrue(isSearch("جستجو"))
    assertFalse(isSearch("Message"))
  }

  private companion object {
    const val CHAT = "com.example.chat"
  }
}

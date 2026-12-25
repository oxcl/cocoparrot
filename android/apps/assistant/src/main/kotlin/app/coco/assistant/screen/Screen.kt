package app.coco.assistant.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.graphics.scale
import app.coco.assistant.Phone.Outcome
import app.coco.assistant.data.Action
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/** What Coco asks before it does something for good: [what] by its own account, and [where], which the phone itself has seen. */
class Request(val what: String, val where: String, val written: String?, private val answer: CompletableDeferred<Boolean>) {
  fun answer(yes: Boolean) = answer.complete(yes).let {}
}

/** Reads the app on the screen and uses it, as [ScreenService] lets it. One thing at a time. */
class Screen(private val context: Context) {
  /** Null while the user hasn't switched it on, or Android has ended it. */
  val service = MutableStateFlow<ScreenService?>(null)

  private val _request = MutableStateFlow<Request?>(null)
  val request: StateFlow<Request?> = _request

  /** The last thing the model was shown. Its numbers and pixels mean something only there. */
  private class Shown(val window: Int, val app: String, val reading: Reading, val bounds: Rect, val scale: Float)

  private class Refused(message: String) : Exception(message)

  private var shown: Shown? = null
  private var next = 1
  private val oneAtATime = Mutex()

  suspend fun run(action: Action.OnScreen): Outcome = withContext(Dispatchers.Main.immediate) {
    oneAtATime.withLock {
      val service = service.value ?: return@withLock Outcome(false, OFF)
      try {
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) throw Refused("The phone is locked. Nothing on it is used then")
        val did = when (action) {
          is Action.See -> null
          is Action.Tap -> service.tap(action)
          is Action.Type -> service.type(action).let { null }
          is Action.Scroll -> service.scroll(action).let { null }
          is Action.Key -> service.press(action.key).let { null }
        }?.let { "Done: $it" } ?: "Done"
        if (action is Action.See) return@withLock service.look(action.picture)
        service.settle()
        // It is done now, whatever the screen shows: a failure would have the model do it again.
        try {
          service.look(picture = false).let { it.copy(text = "$did. ${it.text}") }
        } catch (e: Refused) {
          Outcome(true, "$did. What is on the screen now isn't known: ${e.message}")
        }
      } catch (e: Refused) {
        Outcome(false, e.message!!)
      }
    }
  }

  /** What the user sees right now, a JPEG, for the history only; null where Coco can't or mustn't look. */
  suspend fun picture(): ByteArray? = withContext(Dispatchers.Main.immediate) {
    val service = service.value ?: return@withContext null
    val window = service.appWindow()?.takeIf { it.root?.packageName?.toString() != context.packageName } ?: return@withContext null
    val bounds = Rect().also(window::getBoundsInScreen)
    val image = try {
      service.photograph(window.id, bounds)
    } catch (_: Refused) {
      null
    } ?: return@withContext null
    val scale = PICTURE_WIDTH / maxOf(PICTURE_WIDTH, bounds.width().toFloat())
    withContext(Dispatchers.Default) { image.scale((image.width * scale).toInt(), (image.height * scale).toInt()).jpeg() }
  }

  private suspend fun ScreenService.look(picture: Boolean): Outcome {
    shown = null
    var window = appWindow()
    var root = window?.root
    // One screen is going and the next isn't there yet.
    for (i in 1..OPENING_TRIES) if (root == null) {
      delay(300)
      window = appWindow()
      root = window?.root
    }
    if (window == null || root == null) throw Refused("There is no app on the screen that can be read")
    val app = root.packageName?.toString().orEmpty()
    if (app == packageName) throw Refused("Only Coco itself is on the screen. Open the app that this is about first")
    val bounds = Rect().also(window::getBoundsInScreen)
    val image = photograph(window.id, bounds)
    val scale = PICTURE_WIDTH / maxOf(PICTURE_WIDTH, bounds.width().toFloat())
    val reading = read(root, next)
    next += reading.elements.size
    shown = Shown(window.id, app, reading, bounds, scale)
    // Few words: a game, a map or a picture.
    val drawn = image?.takeIf { picture || reading.text.length < FEW_CHARS }?.scale((bounds.width() * scale).toInt(), (bounds.height() * scale).toInt())
    val about = "On the screen: ${nameOf(app)}${window.title?.let { ", \"$it\"" }.orEmpty()}${drawn?.let { ". The picture is ${it.width}×${it.height}" }.orEmpty()}"
    return Outcome(true, "$about\n${reading.text}", picture = drawn?.let { withContext(Dispatchers.Default) { it.encoded() } })
  }

  /** What the user has in front of them, but for Coco's bar and the keyboard. */
  private fun AccessibilityService.appWindow(): AccessibilityWindowInfo? {
    val all = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
    return all.firstOrNull { it.isActive } ?: all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
  }

  /** Null where Android can't. An app that keeps its screen from being photographed is left alone altogether. */
  private suspend fun ScreenService.photograph(window: Int, bounds: Rect): Bitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    var shot = shoot(window)
    if (shot.error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
      delay(400)
      shot = shoot(window)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      if (shot.error == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) throw Refused(PRIVATE)
      return shot.image
    }
    // Older phones give the whole screen, with such an app in black.
    val whole = shot.image ?: return null
    val part = Rect(bounds)
    if (!part.intersect(0, 0, whole.width, whole.height)) return null
    val image = Bitmap.createBitmap(whole, part.left, part.top, part.width(), part.height())
    if (withContext(Dispatchers.Default) { image.isBlack() }) throw Refused(PRIVATE)
    return image
  }

  /** Says what was tapped, if that has a name. */
  private suspend fun ScreenService.tap(action: Action.Tap): String? {
    val shown = stillShown()
    val element = action.element?.let { shown.find(it) }
    val bounds = Rect()
    val (x, y) = if (element != null) {
      element.node.getBoundsInScreen(bounds)
      bounds.exactCenterX() to bounds.exactCenterY()
    } else {
      (shown.bounds.left + action.x!! / shown.scale) to (shown.bounds.top + action.y!! / shown.scale)
    }
    if (!shown.bounds.contains(x.toInt(), y.toInt())) throw Refused("That is outside of the screen")
    // A place in the picture may be a button with a name, too: the smallest one there.
    val hit = element ?: shown.reading.elements.filter { !it.node.isScrollable || it.node.isClickable }
      .filter { Rect().also(it.node::getBoundsInScreen).contains(x.toInt(), y.toInt()) }
      .minByOrNull { Rect().also(it.node::getBoundsInScreen).run { width() * height() } }
    val label = hit?.label.orEmpty()
    // A picture without a name beside a written text is mostly the one that sends it.
    val unsure = label.isEmpty() && shown.reading.written != null
    if (action.confirm.isNotEmpty() || isRisky(label) || unsure || inSettings(shown.app)) {
      ask(action.confirm, if (label.isEmpty()) "Press a button without a name in ${nameOf(shown.app)}" else "Press \"$label\" in ${nameOf(shown.app)}", shown.reading.written)
      stillShown()
      if (element != null) shown.find(element.number) else unchanged(hit)
    }
    val press = if (action.long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
    if (element != null && (if (action.long) element.node.isLongClickable else element.node.isClickable) && element.node.performAction(press)) return tapped(label)
    if (!touch(Path().apply { moveTo(x, y) }, if (action.long) 800 else 60)) throw Refused("The phone didn't take the tap")
    return tapped(label)
  }

  private fun tapped(label: String) = label.takeIf { it.isNotEmpty() }?.let { "tapped \"$it\"" }

  private suspend fun ScreenService.type(action: Action.Type) {
    val shown = stillShown()
    val element = shown.find(action.element)
    if (element.node.isPassword) throw Refused("That is a password field: only the user writes there")
    if (!element.node.isEditable) throw Refused("Nothing can be written there")
    // Enter sends in many apps, and nothing tells which.
    val sends = action.enter && !isSearch(element.label)
    if (action.confirm.isNotEmpty() || sends || inSettings(shown.app)) {
      ask(action.confirm, "Write in ${nameOf(shown.app)}${if (action.enter) " and press Enter" else ""}", action.text)
      stillShown()
      shown.find(action.element)
    }
    element.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    val text = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text) }
    if (!element.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) throw Refused("The app doesn't let Coco write there")
    if (!action.enter) return
    settle()
    val entered = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && element.node.refresh() && element.node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
    if (!entered) throw Refused("It is written, but Enter couldn't be pressed: see the screen, and look for a button")
  }

  private suspend fun ScreenService.scroll(action: Action.Scroll) {
    val shown = stillShown()
    val area = action.element?.let { shown.find(it).node } ?: shown.reading.elements.map { it.node }.filter { it.isScrollable }.maxByOrNull { Rect().also(it::getBoundsInScreen).run { width() * height() } }
    val bounds = Rect(shown.bounds)
    area?.getBoundsInScreen(bounds)
    if (!bounds.intersect(shown.bounds)) throw Refused("That can't be scrolled")
    // More below is shown by a finger that moves up.
    val across = bounds.width() * 0.3f
    val down = bounds.height() * 0.3f
    val (dx, dy) = when (action.direction) {
      Action.Scroll.Direction.Down -> 0f to -down
      Action.Scroll.Direction.Up -> 0f to down
      Action.Scroll.Direction.Right -> -across to 0f
      Action.Scroll.Direction.Left -> across to 0f
    }
    val finger = Path().apply {
      moveTo(bounds.exactCenterX() - dx, bounds.exactCenterY() - dy)
      lineTo(bounds.exactCenterX() + dx, bounds.exactCenterY() + dy)
    }
    if (!touch(finger, 350)) throw Refused("The phone didn't scroll")
  }

  private fun ScreenService.press(key: Action.Key.Which) {
    val done = performGlobalAction(
      when (key) {
        Action.Key.Which.Back -> AccessibilityService.GLOBAL_ACTION_BACK
        Action.Key.Which.Home -> AccessibilityService.GLOBAL_ACTION_HOME
        Action.Key.Which.Notifications -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
      },
    )
    if (!done) throw Refused("The phone didn't do it")
  }

  /** What the model was shown, if the same app is still there. */
  private fun ScreenService.stillShown(): Shown {
    val shown = shown ?: throw Refused("See the screen first")
    val window = appWindow()
    if (window?.id != shown.window || window.root?.packageName?.toString() != shown.app) throw Refused(CHANGED)
    if (isGuarded(shown.app)) throw Refused("This is where apps are installed and given rights: only the user presses anything here")
    return shown
  }

  private fun Shown.find(number: Int): Element = reading.elements.firstOrNull { it.number == number }.also(::unchanged) ?: throw Refused(CHANGED)

  /** Lists use the same row for something else once they are scrolled. */
  private fun unchanged(element: Element?) {
    if (element == null) return
    val before = element.node.text?.toString() to element.node.contentDescription?.toString()
    if (!element.node.refresh() || before != (element.node.text?.toString() to element.node.contentDescription?.toString())) throw Refused(CHANGED)
  }

  private suspend fun ask(what: String, where: String, written: String?) {
    val answer = CompletableDeferred<Boolean>()
    val yes = try {
      _request.value = Request(what, where, written, answer)
      withTimeoutOrNull(ASKING_MS) { answer.await() }
    } finally {
      _request.value = null
    }
    if (yes == null) throw Refused("The user hasn't answered whether to do this, so it isn't done")
    if (!yes) throw Refused("The user said no to this. Stop here")
  }

  private fun inSettings(app: String) = app == context.packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName

  private fun nameOf(app: String) = try {
    context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() }
  } catch (_: Exception) {
    app
  }

  companion object {
    const val OFF = "Coco may not see or use the screen yet. The user can allow it in the Coco app: Settings, \"Other apps\""
    private const val PRIVATE = "This app keeps its screen private, so Coco doesn't look at it or use it"
    private const val CHANGED = "The screen has changed since. See it again"
    private const val PICTURE_WIDTH = 720f
    private const val FEW_CHARS = 80
    private const val OPENING_TRIES = 10
    private const val ASKING_MS = 40_000L
  }
}

private fun Bitmap.jpeg(): ByteArray = ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()

private fun Bitmap.encoded(): String = Base64.encodeToString(jpeg(), Base64.NO_WRAP)

private fun Bitmap.isBlack(): Boolean {
  val small = scale(90, 180)
  val pixels = IntArray(90 * 180).also { small.getPixels(it, 0, 90, 0, 0, 90, 180) }
  return pixels.all { it and 0xFFFFFF == 0 }
}

/** For how long nothing has to move before the screen counts as still, and how long that is waited for. */
private const val STILL_MS = 450L
private const val MAX_SETTLE_MS = 4_000L

private suspend fun ScreenService.settle() {
  val began = SystemClock.uptimeMillis()
  do delay(100) while (SystemClock.uptimeMillis().let { it - maxOf(changedAt, began) < STILL_MS && it - began < MAX_SETTLE_MS })
}

private suspend fun ScreenService.touch(path: Path, forMs: Long): Boolean {
  val done = CompletableDeferred<Boolean>()
  // Coco's own bar mustn't be in the way.
  untouchable(true)
  try {
    delay(50)
    val callback = object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(g: GestureDescription?) = done.complete(true).let {}
      override fun onCancelled(g: GestureDescription?) = done.complete(false).let {}
    }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, forMs)).build()
    return dispatchGesture(gesture, callback, null) && withTimeoutOrNull(3_000) { done.await() } == true
  } finally {
    untouchable(false)
  }
}

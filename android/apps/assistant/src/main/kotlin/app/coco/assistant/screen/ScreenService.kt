package app.coco.assistant.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import app.coco.assistant.AssistantApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The one switch in the phone's settings behind everything that Coco does beside its own screens: its bar over other apps, opening
 * apps from there, seeing the screen ([Screen]) and using it. It does nothing by itself.
 */
class ScreenService : AccessibilityService() {
  /** When something on the screen last changed (uptime). Nothing else is taken from what Android tells. */
  var changedAt = 0L
    private set
  private val scope = MainScope()
  private var bar: Overlay? = null
  private var question: Overlay? = null

  override fun onServiceConnected() {
    val app = application as AssistantApp
    app.screen.service.value = this
    scope.launch {
      app.floating.collect { floating ->
        if (floating == null) bar = bar.also { it?.close() }.let { null }
        else if (bar == null) bar = Overlay(this@ScreenService, Gravity.TOP or Gravity.END, wide = false) { app.floating.state()?.let { FloatingBar(it, onDrag = { x, y -> bar?.move(x, y) }) } }
      }
    }
    scope.launch {
      app.screen.request.collect { request ->
        question?.close()
        question = request?.let { Overlay(this@ScreenService, Gravity.BOTTOM, wide = true) { RequestCard(it) } }
      }
    }
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (event.packageName != packageName) changedAt = SystemClock.uptimeMillis()
  }

  override fun onInterrupt() = Unit

  override fun onDestroy() {
    val app = application as AssistantApp
    if (app.screen.service.value === this) app.screen.service.value = null
    scope.cancel()
    bar?.close()
    question?.close()
    super.onDestroy()
  }

  fun untouchable(on: Boolean) {
    bar?.untouchable(on)
  }

  class Shot(val image: Bitmap?, val error: Int = 0)

  /** The [window] alone where Android can do that (14 and later), else the whole screen. */
  @RequiresApi(Build.VERSION_CODES.R)
  suspend fun shoot(window: Int): Shot {
    val shot = CompletableDeferred<Shot>()
    val callback = object : TakeScreenshotCallback {
      override fun onSuccess(result: ScreenshotResult) {
        val image = result.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }
        shot.complete(Shot(image))
      }
      override fun onFailure(error: Int) = shot.complete(Shot(null, error)).let {}
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) takeScreenshotOfWindow(window, mainExecutor, callback)
    else takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, callback)
    return shot.await()
  }
}

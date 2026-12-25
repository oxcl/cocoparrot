package app.coco.assistant.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.coco.assistant.AssistantBrand
import app.coco.core.ui.CocoTheme

/** Something of Coco's over the other apps. The app under it stays in use, with its keyboard. */
class Overlay(service: AccessibilityService, gravity: Int, wide: Boolean, content: @Composable () -> Unit) : SavedStateRegistryOwner {
  private val windows = service.getSystemService(WindowManager::class.java)
  private val registry = LifecycleRegistry(this)
  private val saved = SavedStateRegistryController.create(this)
  override val lifecycle: Lifecycle get() = registry
  override val savedStateRegistry get() = saved.savedStateRegistry

  private val params = LayoutParams(
    if (wide) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT,
    LayoutParams.WRAP_CONTENT,
    LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    LayoutParams.FLAG_NOT_FOCUSABLE,
    PixelFormat.TRANSLUCENT,
  ).apply {
    this.gravity = gravity
    // Away from the top bars, the keyboard and the camera's buttons.
    if (gravity and Gravity.TOP == Gravity.TOP) y = service.resources.displayMetrics.heightPixels / 5
  }
  private val view = ComposeView(service).apply {
    filterTouchesWhenObscured = true // another app's window over the question can't make the user say yes
    setViewTreeLifecycleOwner(this@Overlay)
    setViewTreeSavedStateRegistryOwner(this@Overlay)
    setContent { CocoTheme(AssistantBrand) { content() } }
  }

  init {
    saved.performRestore(null)
    registry.currentState = Lifecycle.State.RESUMED
    windows.addView(view, params)
  }

  /** By so many pixels, from the end and the top. */
  fun move(x: Float, y: Float) {
    params.x = (params.x - x.toInt()).coerceAtLeast(0)
    params.y = (params.y + y.toInt()).coerceAtLeast(0)
    windows.updateViewLayout(view, params)
  }

  fun untouchable(on: Boolean) {
    params.flags = if (on) params.flags or LayoutParams.FLAG_NOT_TOUCHABLE else params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
    windows.updateViewLayout(view, params)
  }

  fun close() {
    registry.currentState = Lifecycle.State.DESTROYED
    windows.removeViewImmediate(view)
  }
}

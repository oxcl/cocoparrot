package app.coco.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import app.coco.assistant.data.Action
import app.coco.assistant.screen.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Does what Coco is asked to do with the phone. */
class Phone(private val context: Context, private val screen: Screen) {
  /** The screen of Coco's that is in front, if one is. Only from there can the phone be unlocked. */
  var front: Activity? = null

  /** What came of an action, in words for the model; with a [picture] of the screen (a JPEG in base64) if there is one. */
  data class Outcome(val ok: Boolean, val text: String, val picture: String? = null)

  private val lock = context.getSystemService(KeyguardManager::class.java)

  suspend fun run(action: Action): Outcome = try {
    when (action) {
      is Action.Flashlight -> flashlight(action.on)
      Action.ToggleFlashlight -> flashlight(null)
      Action.Close -> Outcome(true, "The conversation is over")
      Action.Unlock -> if (unlock()) Outcome(true, "The phone is unlocked") else Outcome(false, LOCKED)
      is Action.OnScreen -> onScreen(action)
      is Action.Camera -> camera(action.mode)
      is Action.OpenApp -> openApp(action.name, action.exact)
      is Action.Timer -> clock(
        Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, action.seconds), action.label, "The timer is set for ${action.seconds} seconds",
      )
      is Action.Volume -> volume(action.percent)
    }
  } catch (_: ActivityNotFoundException) {
    Outcome(false, "No app on this phone does that")
  } catch (_: CameraAccessException) {
    Outcome(false, "Another app is using the camera")
  } catch (_: SecurityException) {
    Outcome(false, "The phone doesn't allow it")
  }

  /** [on]: null for the other way round. */
  private suspend fun flashlight(on: Boolean?): Outcome {
    val cameras = context.getSystemService(CameraManager::class.java)
    val lit = cameras.cameraIdList.filter { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    val back = lit.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: lit.firstOrNull()
    if (back == null) return Outcome(false, "This phone has no flashlight")
    val wanted = on ?: !isLit(cameras, back)
    cameras.setTorchMode(back, wanted)
    return Outcome(true, "The flashlight is ${if (wanted) "on" else "off"}")
  }

  /** Android says it only to someone who listens for changes, at once and then at each. */
  private suspend fun isLit(cameras: CameraManager, camera: String): Boolean = withTimeoutOrNull(500) {
    suspendCancellableCoroutine { asked ->
      val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
          if (id != camera || !asked.isActive) return
          cameras.unregisterTorchCallback(this)
          asked.resume(enabled)
        }
      }
      asked.invokeOnCancellation { cameras.unregisterTorchCallback(callback) }
      cameras.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
    }
  } ?: false

  /** Over the lock screen it is the camera that shows no earlier pictures. */
  private fun camera(mode: Action.Camera.Mode): Outcome {
    val intent = Intent(
      when {
        lock.isKeyguardLocked -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
        mode == Action.Camera.Mode.Video -> MediaStore.INTENT_ACTION_VIDEO_CAMERA
        else -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
      },
    )
    // Android has no official way to ask for the front camera; many camera apps know one of these.
    if (mode == Action.Camera.Mode.Selfie) intent.putExtra("android.intent.extras.CAMERA_FACING", 1).putExtra("android.intent.extras.LENS_FACING_FRONT", 1).putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
    return start(intent, "The camera is open")
  }

  private suspend fun openApp(name: String, exact: Boolean): Outcome {
    val packages = context.packageManager
    val apps = withContext(Dispatchers.IO) { installedApps(context) }
    val label = bestMatch(name, apps.map { it.first }, exact) ?: return Outcome(false, "There is no app called $name on this phone")
    val start = packages.getLaunchIntentForPackage(apps.first { it.first == label }.second) ?: return Outcome(false, "$label can't be opened")
    if (!unlock()) return Outcome(false, LOCKED)
    return start(start, "$label is open")
  }

  /** The clock app does it without showing itself. */
  private suspend fun clock(intent: Intent, label: String, done: String): Outcome {
    if (!unlock()) return Outcome(false, LOCKED)
    if (label.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
    return start(intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true), done)
  }

  private fun volume(percent: Int): Outcome {
    val audio = context.getSystemService(AudioManager::class.java)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * percent / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
    return Outcome(true, "The volume is at $percent percent")
  }

  private fun start(intent: Intent, done: String): Outcome {
    (front ?: screen.service.value ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return Outcome(true, done)
  }

  /** The card gives way to the app under it, and Coco goes on as its small bar. */
  private suspend fun onScreen(action: Action.OnScreen): Outcome {
    if (lock.isKeyguardLocked && !unlock()) return Outcome(false, LOCKED)
    if (screen.service.value != null) (front as? AssistActivity)?.let {
      it.giveWay()
      delay(CARD_LEAVES_MS)
    }
    return screen.run(action)
  }

  /** What the screen shows after [action], a JPEG; null if that says nothing or can't be known. */
  suspend fun pictureAfter(action: Action): ByteArray? {
    if (action !is Action.OnScreen && action !is Action.OpenApp || lock.isKeyguardLocked) return null
    if (action is Action.OpenApp) delay(APP_OPENS_MS)
    return screen.picture()
  }

  /** Android asks for the PIN or the finger. */
  private suspend fun unlock(): Boolean {
    if (!lock.isKeyguardLocked) return true
    val activity = front ?: return false
    return withTimeoutOrNull(UNLOCK_MS) { unlock(activity) } == true
  }

  private suspend fun unlock(activity: Activity): Boolean = suspendCancellableCoroutine { asked ->
    lock.requestDismissKeyguard(activity, object : KeyguardManager.KeyguardDismissCallback() {
      override fun onDismissSucceeded() = answer(true)
      override fun onDismissCancelled() = answer(false)
      override fun onDismissError() = answer(false)
      private fun answer(yes: Boolean) { if (asked.isActive) asked.resume(yes) }
    })
  }

  private companion object {
    const val LOCKED = "The phone is still locked"
    const val UNLOCK_MS = 40_000L
    const val CARD_LEAVES_MS = 300L
    const val APP_OPENS_MS = 1_500L
  }
}

/** The names under the icons, and the packages behind them. */
fun installedApps(context: Context): List<Pair<String, String>> = context.packageManager.let { packages ->
  packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(packages).toString() to it.activityInfo.packageName }
}

/** What people call an app, and what is written under its icon; both without spaces. */
internal val OTHER_NAMES = mapOf(
  "twitter" to "x", "insta" to "instagram", "googlemaps" to "maps",
  "توییتر" to "x", "تویتر" to "x", "ایکس" to "x", "تلگرام" to "telegram", "اینستاگرام" to "instagram", "اینستا" to "instagram", "واتساپ" to "whatsapp", "واتسپ" to "whatsapp",
  "یوتیوب" to "youtube", "جیمیل" to "gmail", "کروم" to "chrome", "نقشه" to "maps", "گوگلمپ" to "maps", "اسپاتیفای" to "spotify", "تنظیمات" to "settings",
)

/** The app that is meant by [name]: the very same name or another one it goes by, or else (unless [exact]) the closest that begins with it, has it inside or is inside it. */
internal fun bestMatch(name: String, labels: List<String>, exact: Boolean): String? {
  fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
  val wanted = plain(name).ifEmpty { return null }
  val known = labels.associateWith(::plain).filterValues { it.isNotEmpty() }
  fun shortest(fits: (String) -> Boolean) = known.filterValues(fits).minByOrNull { it.value.length }?.key
  shortest { it == wanted }?.let { return it }
  OTHER_NAMES[wanted]?.let { real -> shortest { it == real } }?.let { return it }
  if (exact || wanted.length < 3) return null
  return shortest { it.startsWith(wanted) } ?: shortest { wanted in it } ?: known.filterValues { it.length > 3 && it in wanted }.maxByOrNull { it.value.length }?.key
}

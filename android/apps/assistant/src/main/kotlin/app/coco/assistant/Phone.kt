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
import android.provider.AlarmClock
import android.provider.MediaStore
import app.coco.assistant.call.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** What the assistant can do with the phone. Each answers in words for the model. */
class Phone(private val context: Context) {
  /** The card, while it is on the screen. Only from there can the phone be unlocked and an app be opened. */
  var front: Activity? = null

  private val lock = context.getSystemService(KeyguardManager::class.java)

  val tools: List<Tool> = listOf(
    tool("open_app", "Opens an app.", { string("name", "As it is written under its icon, mostly in Latin letters, e.g. Instagram") }) { openApp(it.text("name")) },
    tool("open_camera", "Opens the camera. The user presses the shutter.", { choice("mode", "photo", "selfie", "video") }) { camera(it.text("mode")) },
    tool("flashlight", "Turns the flashlight on or off.", { putJsonObject("on") { put("type", "boolean") } }) { flashlight((it["on"] as? JsonPrimitive)?.booleanOrNull == true) },
    tool("set_timer", "Starts a timer, for a length of time.", { whole("seconds"); string("label") }, setOf("label")) {
      val seconds = it.number("seconds", 1..86_400)
      clock(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds), it.text("label"), "The timer is set for $seconds seconds")
    },
    tool("set_alarm", "Sets an alarm in the phone's clock for the next time it is that hour and minute.", { whole("hour"); whole("minute"); string("label") }, setOf("label")) {
      val hour = it.number("hour", 0..23)
      val minute = it.number("minute", 0..59)
      clock(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute), it.text("label"), "The alarm is set for %d:%02d".format(hour, minute))
    },
    tool("set_volume", "Sets how loud music and videos are, from 0 to 100.", { whole("percent") }) { volume(it.number("percent", 0..100)) },
  )

  private fun tool(name: String, about: String, properties: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit, optional: Set<String> = emptySet(), run: suspend (JsonObject) -> String) =
    Tool(name, about, buildJsonObject(properties), optional) {
      withContext(Dispatchers.Main) {
        try {
          run(it)
        } catch (_: ActivityNotFoundException) {
          "Failed: no app on this phone does that"
        } catch (_: CameraAccessException) {
          "Failed: another app is using the camera"
        } catch (_: SecurityException) {
          "Failed: the phone doesn't allow it"
        }
      }
    }

  private fun flashlight(on: Boolean): String {
    val cameras = context.getSystemService(CameraManager::class.java)
    val lit = cameras.cameraIdList.filter { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    val back = lit.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: lit.firstOrNull()
    if (back == null) return "Failed: this phone has no flashlight"
    cameras.setTorchMode(back, on)
    return "The flashlight is ${if (on) "on" else "off"}"
  }

  /** Over the lock screen it is the camera that shows no earlier pictures. */
  private fun camera(mode: String): String {
    val intent = Intent(
      when {
        lock.isKeyguardLocked -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
        mode == "video" -> MediaStore.INTENT_ACTION_VIDEO_CAMERA
        else -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
      },
    )
    // Android has no official way to ask for the front camera; many camera apps know one of these.
    if (mode == "selfie") intent.putExtra("android.intent.extras.CAMERA_FACING", 1).putExtra("android.intent.extras.LENS_FACING_FRONT", 1).putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
    return start(intent, "The camera is open")
  }

  private suspend fun openApp(name: String): String {
    val packages = context.packageManager
    val apps = withContext(Dispatchers.IO) { installedApps(context) }
    val label = bestMatch(name, apps.map { it.first }) ?: return "Failed: there is no app called $name on this phone"
    val start = packages.getLaunchIntentForPackage(apps.first { it.first == label }.second) ?: return "Failed: $label can't be opened"
    if (!unlock()) return LOCKED
    return start(start, "$label is open")
  }

  /** The clock app does it without showing itself. */
  private suspend fun clock(intent: Intent, label: String, done: String): String {
    if (!unlock()) return LOCKED
    if (label.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
    return start(intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true), done)
  }

  private fun volume(percent: Int): String {
    val audio = context.getSystemService(AudioManager::class.java)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * percent / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
    return "The volume is at $percent percent"
  }

  private fun start(intent: Intent, done: String): String {
    (front ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return done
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
    const val LOCKED = "Failed: the phone is still locked"
    const val UNLOCK_MS = 40_000L
  }
}

private fun kotlinx.serialization.json.JsonObjectBuilder.string(name: String, about: String? = null) = putJsonObject(name) {
  put("type", "string")
  if (about != null) put("description", about)
}

private fun kotlinx.serialization.json.JsonObjectBuilder.whole(name: String) = putJsonObject(name) { put("type", "integer") }
private fun kotlinx.serialization.json.JsonObjectBuilder.choice(name: String, vararg of: String) = putJsonObject(name) {
  put("type", "string")
  putJsonArray("enum") { of.forEach { add(it) } }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty().trim().take(100)
private fun JsonObject.number(key: String, range: IntRange) = (get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it in range } ?: throw IllegalArgumentException("$key has to be from ${range.first} to ${range.last}")

/** The names under the icons, and the packages behind them. */
fun installedApps(context: Context): List<Pair<String, String>> = context.packageManager.let { packages ->
  packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(packages).toString() to it.activityInfo.packageName }
}

/** What people call an app, and what is written under its icon; both without spaces. */
private val OTHER_NAMES = mapOf(
  "twitter" to "x", "insta" to "instagram", "googlemaps" to "maps",
  "توییتر" to "x", "تویتر" to "x", "ایکس" to "x", "تلگرام" to "telegram", "اینستاگرام" to "instagram", "اینستا" to "instagram", "واتساپ" to "whatsapp", "واتسپ" to "whatsapp",
  "یوتیوب" to "youtube", "جیمیل" to "gmail", "کروم" to "chrome", "نقشه" to "maps", "گوگلمپ" to "maps", "اسپاتیفای" to "spotify", "تنظیمات" to "settings",
)

/** The app that is meant by [name]: the very same name or another one it goes by, or else the closest that begins with it, has it inside or is inside it. */
internal fun bestMatch(name: String, labels: List<String>): String? {
  fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
  val wanted = plain(name).ifEmpty { return null }
  val known = labels.associateWith(::plain).filterValues { it.isNotEmpty() }
  fun shortest(fits: (String) -> Boolean) = known.filterValues(fits).minByOrNull { it.value.length }?.key
  shortest { it == wanted }?.let { return it }
  OTHER_NAMES[wanted]?.let { real -> shortest { it == real } }?.let { return it }
  if (wanted.length < 3) return null
  return shortest { it.startsWith(wanted) } ?: shortest { wanted in it } ?: known.filterValues { it.length > 3 && it in wanted }.maxByOrNull { it.value.length }?.key
}

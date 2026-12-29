package app.coco.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import app.coco.core.network.CocoJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCameraCharacteristics

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneTest {
  private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
  private val phone = Phone(activity).apply { front = activity }
  private fun started(): Intent = shadowOf(activity).nextStartedActivity

  private fun run(name: String, arguments: String): String = runBlocking {
    val done = async(Dispatchers.Default) { phone.tools.first { it.name == name }.run(CocoJson.parseToJsonElement(arguments) as JsonObject) }
    while (!done.isCompleted) {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(5)
    }
    done.await()
  }

  @Test fun `lights the flash beside the main camera`() {
    val cameras = activity.getSystemService(CameraManager::class.java)
    assertEquals("Failed: this phone has no flashlight", run("flashlight", """{"on":true}"""))
    for ((id, facing) in listOf("front" to CameraCharacteristics.LENS_FACING_FRONT, "back" to CameraCharacteristics.LENS_FACING_BACK)) {
      val about = ShadowCameraCharacteristics.newCameraCharacteristics()
      Shadow.extract<ShadowCameraCharacteristics>(about).run {
        set(CameraCharacteristics.FLASH_INFO_AVAILABLE, true)
        set(CameraCharacteristics.LENS_FACING, facing)
      }
      shadowOf(cameras).addCamera(id, about)
    }
    assertEquals("The flashlight is on", run("flashlight", """{"on":true}"""))
    assertTrue(shadowOf(cameras).getTorchMode("back"))
    run("flashlight", """{"on":false}""")
    assertEquals(false, shadowOf(cameras).getTorchMode("back"))
  }

  @Test fun `opens the camera, the safe one over the lock screen`() {
    run("open_camera", """{"mode":"photo"}""")
    assertEquals(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, started().action)
    run("open_camera", """{"mode":"video"}""")
    assertEquals(MediaStore.INTENT_ACTION_VIDEO_CAMERA, started().action)
    shadowOf(activity.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    run("open_camera", """{"mode":"selfie"}""")
    assertEquals(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE, started().action)
  }

  @Test fun `opens an app that is there, but not from a locked phone`() {
    val name = ComponentName("com.example.chat", "com.example.chat.Main")
    val main = ActivityInfo().apply { packageName = name.packageName; this.name = name.className; nonLocalizedLabel = "WhatsApp" }
    shadowOf(activity.packageManager).run {
      addActivityIfNotPresent(name)
      addOrUpdateActivity(main)
      addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
    assertEquals("WhatsApp is open", run("open_app", """{"name":"whatsapp"}"""))
    assertEquals(name.packageName, started().component?.packageName)
    assertEquals("Failed: there is no app called door on this phone", run("open_app", """{"name":"door"}"""))
    shadowOf(activity.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    phone.front = null
    assertEquals("Failed: the phone is still locked", run("open_app", """{"name":"whatsapp"}"""))
  }

  @Test fun `sets timers, alarms and the volume`() {
    run("set_timer", """{"seconds":90,"label":"Tea"}""")
    started().run {
      assertEquals(AlarmClock.ACTION_SET_TIMER, action)
      assertEquals(90, getIntExtra(AlarmClock.EXTRA_LENGTH, 0))
      assertEquals("Tea", getStringExtra(AlarmClock.EXTRA_MESSAGE))
    }
    assertEquals("The alarm is set for 7:05", run("set_alarm", """{"hour":7,"minute":5}"""))
    started().run {
      assertEquals(AlarmClock.ACTION_SET_ALARM, action)
      assertEquals(listOf(7, 5), listOf(getIntExtra(AlarmClock.EXTRA_HOUR, 0), getIntExtra(AlarmClock.EXTRA_MINUTES, 0)))
    }
    assertThrows(IllegalArgumentException::class.java) { run("set_alarm", """{"hour":25,"minute":5}""") }
    val audio = activity.getSystemService(AudioManager::class.java)
    run("set_volume", """{"percent":100}""")
    assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_MUSIC))
  }

  @Test fun `finds the app that is meant`() {
    val apps = listOf("WhatsApp Business", "WhatsApp", "Maps", "Coco Birthday", "X", "Settings")
    for (name in listOf("whats app", "whats", "واتساپ")) assertEquals("WhatsApp", bestMatch(name, apps))
    assertEquals("Maps", bestMatch("Google Maps", apps))
    assertEquals("Coco Birthday", bestMatch("birthday", apps))
    assertNull(bestMatch("Instagram", apps))
    for (name in listOf("Twitter", "توییتر")) assertEquals("X", bestMatch(name, apps))
  }
}

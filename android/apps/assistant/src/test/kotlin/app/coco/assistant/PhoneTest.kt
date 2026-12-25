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
import android.provider.AlarmClock
import android.provider.MediaStore
import app.coco.assistant.data.Action
import app.coco.assistant.data.Action.Camera.Mode
import app.coco.assistant.data.CallEvent
import app.coco.assistant.screen.Screen
import app.coco.core.network.CocoJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
  private val screen = Screen(activity)
  private val phone = Phone(activity, screen).apply { front = activity }
  private fun run(action: Action) = runBlocking { phone.run(action) }
  private fun started(): Intent = shadowOf(activity).nextStartedActivity

  @Test fun `lights the flash beside the main camera`() {
    val cameras = activity.getSystemService(CameraManager::class.java)
    assertEquals(Phone.Outcome(false, "This phone has no flashlight"), run(Action.Flashlight(true)))
    for ((id, facing) in listOf("front" to CameraCharacteristics.LENS_FACING_FRONT, "back" to CameraCharacteristics.LENS_FACING_BACK)) {
      val about = ShadowCameraCharacteristics.newCameraCharacteristics()
      Shadow.extract<ShadowCameraCharacteristics>(about).run {
        set(CameraCharacteristics.FLASH_INFO_AVAILABLE, true)
        set(CameraCharacteristics.LENS_FACING, facing)
      }
      shadowOf(cameras).addCamera(id, about)
    }
    assertTrue(run(Action.Flashlight(true)).ok)
    assertTrue(shadowOf(cameras).getTorchMode("back"))
    run(Action.Flashlight(false))
    assertEquals(false, shadowOf(cameras).getTorchMode("back"))
  }

  @Test fun `opens the camera, the safe one over the lock screen`() {
    assertTrue(run(Action.Camera(Mode.Photo)).ok)
    assertEquals(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, started().action)
    run(Action.Camera(Mode.Video))
    assertEquals(MediaStore.INTENT_ACTION_VIDEO_CAMERA, started().action)
    shadowOf(activity.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    run(Action.Camera(Mode.Selfie))
    assertEquals(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE, started().action)
  }

  @Test fun `opens an app that is there`() {
    val name = ComponentName("com.example.chat", "com.example.chat.Main")
    val main = ActivityInfo().apply { packageName = name.packageName; this.name = name.className; nonLocalizedLabel = "WhatsApp" }
    shadowOf(activity.packageManager).run {
      addActivityIfNotPresent(name)
      addOrUpdateActivity(main)
      addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }
    assertEquals(Phone.Outcome(true, "WhatsApp is open"), run(Action.OpenApp("whatsapp", exact = true)))
    assertEquals(name.packageName, started().component?.packageName)
    assertEquals(Phone.Outcome(false, "There is no app called door on this phone"), run(Action.OpenApp("door", exact = false)))
  }

  @Test fun `sets timers and the volume`() {
    assertTrue(run(Action.Timer(90, "Tea")).ok)
    started().run {
      assertEquals(AlarmClock.ACTION_SET_TIMER, action)
      assertEquals(90, getIntExtra(AlarmClock.EXTRA_LENGTH, 0))
      assertEquals("Tea", getStringExtra(AlarmClock.EXTRA_MESSAGE))
    }
    val audio = activity.getSystemService(AudioManager::class.java)
    run(Action.Volume(100))
    assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_MUSIC))
  }

  @Test fun `says that it may not see the screen, and unlocks only from a screen of its own`() {
    assertEquals(Phone.Outcome(false, Screen.OFF), run(Action.See(false)))
    assertEquals(Phone.Outcome(true, "The phone is unlocked"), run(Action.Unlock))
    shadowOf(activity.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    phone.front = null
    assertEquals(Phone.Outcome(false, "The phone is still locked"), run(Action.Unlock))
    assertEquals(Phone.Outcome(false, "The phone is still locked"), run(Action.See(false)))
  }

  @Test fun `finds the app that is meant`() {
    val apps = listOf("WhatsApp Business", "WhatsApp", "Maps", "Coco Birthday", "X", "Settings")
    assertEquals("WhatsApp", bestMatch("whats app", apps, exact = true))
    assertNull(bestMatch("whats", apps, exact = true))
    assertEquals("WhatsApp", bestMatch("whats", apps, exact = false))
    assertEquals("Maps", bestMatch("Google Maps", apps, exact = false))
    assertEquals("Coco Birthday", bestMatch("birthday", apps, exact = false))
    assertNull(bestMatch("Instagram", apps, exact = false))
    for (name in listOf("Twitter", "توییتر")) assertEquals("X", bestMatch(name, apps, exact = true))
    assertEquals("WhatsApp", bestMatch("واتساپ", apps, exact = true))
  }

  @Test fun `understands what the server sends`() {
    fun read(action: String) = (CocoJson.decodeFromString(CallEvent.serializer(), """{"type":"do","id":"1","action":$action}""") as CallEvent.Do).action
    assertEquals(Action.Flashlight(true), read("""{"type":"flashlight","on":true}"""))
    assertEquals(Action.Camera(Mode.Selfie), read("""{"type":"camera","mode":"selfie"}"""))
    assertEquals(Action.OpenApp("x", true), read("""{"type":"open_app","name":"x","exact":true}"""))
    assertEquals(Action.Timer(5, ""), read("""{"type":"timer","seconds":5,"label":""}"""))
    assertEquals(Action.ToggleFlashlight, read("""{"type":"toggle_flashlight"}"""))
    assertEquals(Action.Close, read("""{"type":"close"}"""))
    assertEquals(Action.Volume(50), read("""{"type":"volume","percent":50}"""))
    assertEquals(Action.Unlock, read("""{"type":"unlock"}"""))
    assertEquals(Action.See(true), read("""{"type":"see","picture":true}"""))
    assertEquals(Action.Tap(x = 3, y = 4, long = false, confirm = "Send"), read("""{"type":"tap","x":3,"y":4,"long":false,"confirm":"Send"}"""))
    assertEquals(Action.Type(9, "Hi", false, ""), read("""{"type":"type","element":9,"text":"Hi","enter":false,"confirm":""}"""))
    assertEquals(Action.Scroll(direction = Action.Scroll.Direction.Down), read("""{"type":"scroll","direction":"down"}"""))
    assertEquals(Action.Key(Action.Key.Which.Back), read("""{"type":"key","key":"back"}"""))
  }
}

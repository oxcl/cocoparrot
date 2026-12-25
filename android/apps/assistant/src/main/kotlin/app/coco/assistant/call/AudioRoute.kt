package app.coco.assistant.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/** Makes the phone sound like in a hands-free call while the assistant talks: a headset if there is one, else the loudspeaker; music pauses. */
class AudioRoute(context: Context) {
  private val manager = context.getSystemService(AudioManager::class.java)
  private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    .build()

  fun open() {
    manager.requestAudioFocus(focus)
    manager.mode = AudioManager.MODE_IN_COMMUNICATION
    if (Build.VERSION.SDK_INT >= 31) {
      val devices = manager.availableCommunicationDevices
      (HEADSETS + AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).firstNotNullOfOrNull { type -> devices.find { it.type == type } }?.let(manager::setCommunicationDevice)
    } else {
      @Suppress("DEPRECATION")
      manager.isSpeakerphoneOn = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in HEADSETS }
    }
  }

  fun close() {
    if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
    else @Suppress("DEPRECATION") { manager.isSpeakerphoneOn = false }
    manager.mode = AudioManager.MODE_NORMAL
    manager.abandonAudioFocusRequest(focus)
  }

  private companion object {
    val HEADSETS = listOf(26 /* TYPE_BLE_HEADSET, Android 12 */, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
  }
}

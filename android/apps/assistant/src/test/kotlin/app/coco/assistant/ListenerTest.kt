package app.coco.assistant

import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.call.Levels
import app.coco.assistant.call.Listener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListenerTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
  private fun recognizer() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

  @Test fun `it listens again after silence, not while muted, and gives up on a broken recognizer`() {
    val service = ComponentName(context, "Recognizer")
    shadowOf(context.packageManager).run {
      addServiceIfNotPresent(service)
      addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }
    val scope = CoroutineScope(Dispatchers.Main)
    val muted = MutableStateFlow(false)
    val listener = Listener(context, Levels())

    val said = scope.async { listener.hear(muted) }
    settle()
    recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
    settle()
    val before = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
    muted.value = true
    settle()
    muted.value = false
    settle()
    assertTrue(before !== ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    assertFalse(said.isCompleted)
    recognizer().triggerOnResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Hello", "Hallo")) })
    settle()
    assertEquals("Hello", said.getCompleted())

    val broken = scope.async { runCatching { listener.hear(muted) } }
    repeat(3) {
      settle()
      recognizer().triggerOnError(SpeechRecognizer.ERROR_CLIENT)
    }
    settle()
    assertTrue(broken.getCompleted().isFailure)
  }
}

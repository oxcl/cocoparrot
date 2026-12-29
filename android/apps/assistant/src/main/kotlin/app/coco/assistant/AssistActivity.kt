package app.coco.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.account.LoginState
import app.coco.assistant.call.CallModel
import app.coco.assistant.call.CallState
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Problem
import app.coco.assistant.ui.AssistCard
import app.coco.core.common.Xiaomi
import app.coco.core.onboarding.appSettings
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PeekScaffold

/**
 * The assistant, opened by the phone's assistant gesture or button (or "Talk" in the app): a card at the bottom that
 * listens at once, also over the lock screen. It hangs up when it leaves the screen.
 */
class AssistActivity : ComponentActivity() {
  private val app get() = application as AssistantApp
  private val model: CallModel get() = app.call

  /** Why no call can start, if so. */
  private var blocked by mutableStateOf<Problem?>(null)
  private val microphone = registerForActivityResult(RequestPermission()) { granted ->
    if (granted) model.start() else blocked = Problem.Microphone
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) begin() // before anything is drawn: the first word may already be on its way
    enableEdgeToEdge()
    setContent {
      CocoTheme(AssistantBrand) {
        val state by model.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.over) { if (state.over) close() }
        val talking = blocked == null && state.phase != Phase.Ended
        LaunchedEffect(talking) {
          if (talking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        PeekScaffold(onDismiss = ::close) {
          AssistCard(blocked?.let { CallState().ended(it) } ?: state, model.levels, app.settings.name, onMute = model::toggleMute, onRetry = ::begin, onOpenApp = ::openApp, onOpenSettings = ::openSettings, onClose = ::close)
        }
      }
    }
  }

  /** The gesture again, with the card still open. */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    begin()
  }

  override fun onStart() {
    super.onStart()
    app.phone.front = this
  }

  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) close()
  }

  private fun close() {
    if (app.phone.front === this) {
      app.phone.front = null
      model.stop()
    }
    finish()
  }

  private fun begin() {
    blocked = null
    when {
      // The phone would hide the card behind the lock screen: don't listen unseen.
      getSystemService(KeyguardManager::class.java).isKeyguardLocked && !Xiaomi.allows(this, Xiaomi.Switch.LockScreen) -> unlocked(::begin)
      app.chatGpt.state.value != LoginState.In -> blocked = Problem.ChatGpt
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> model.start()
      else -> unlocked { microphone.launch(Manifest.permission.RECORD_AUDIO) }
    }
  }

  /** Does [then] once the phone is unlocked, which Android asks for if it isn't: only the card itself can be over the lock screen. */
  private fun unlocked(then: () -> Unit) {
    val lock = getSystemService(KeyguardManager::class.java)
    if (!lock.isKeyguardLocked) return then()
    lock.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
      override fun onDismissSucceeded() = then()
    })
  }

  /** This app's page in the phone's settings, with its permissions. */
  private fun openSettings() = unlocked {
    startActivity(appSettings(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    close()
  }

  private fun openApp() = unlocked {
    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    close()
  }
}

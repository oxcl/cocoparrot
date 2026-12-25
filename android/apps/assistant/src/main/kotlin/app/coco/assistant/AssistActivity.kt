package app.coco.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.coco.assistant.call.CallModel
import app.coco.assistant.call.Phase
import app.coco.assistant.call.Problem
import app.coco.assistant.ui.AssistCard
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.common.Xiaomi
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PeekScaffold
import kotlinx.coroutines.launch

/**
 * The assistant, opened by the phone's assistant gesture or button (or "Talk to Coco" in the app): a card at the bottom that
 * listens at once, also over the lock screen. Closing or leaving it hangs up.
 */
class AssistActivity : ComponentActivity() {
  private val model: CallModel by viewModels()

  /** Why no call can start, if so. */
  private var blocked by mutableStateOf<Problem?>(null)
  private val microphone = registerForActivityResult(RequestPermission()) { granted ->
    if (granted) start() else blocked = Problem.Microphone
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) begin() // before anything is drawn: the first word may already be on its way
    val phone = Phone(this)
    lifecycleScope.launch {
      model.tasks.collect { task ->
        // Beside each other: one may wait for the phone to be unlocked.
        launch { if (phone.run(task).left) finish() }
      }
    }
    enableEdgeToEdge()
    setContent {
      CocoTheme(AssistantBrand) {
        val state by model.state.collectAsStateWithLifecycle()
        val talking = blocked == null && state.phase != Phase.Ended
        LaunchedEffect(talking) {
          if (talking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        PeekScaffold(onDismiss = ::finish) {
          AssistCard(blocked?.let { state.ended(it) } ?: state, model.levels, onMute = model::toggleMute, onInterrupt = model::interrupt, onAnswerNow = model::answerNow, onRetry = ::begin, onOpenApp = ::openApp, onOpenSettings = ::openSettings, onClose = ::finish)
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

  override fun onStop() {
    super.onStop()
    if (isChangingConfigurations) return
    model.stop()
    finish()
  }

  private fun start() = model.start(intent.getStringExtra(CONVERSATION))

  private fun begin() {
    blocked = null
    when {
      // The phone would hide the card behind the lock screen: don't listen unseen.
      getSystemService(KeyguardManager::class.java).isKeyguardLocked && !Xiaomi.allows(this, Xiaomi.Switch.LockScreen) -> unlocked(::begin)
      CocoAuth.account.state.value !is AccountState.SignedIn -> blocked = Problem.SignIn
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> start()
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
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    finish()
  }

  private fun openApp() = unlocked {
    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    finish()
  }

  companion object {
    /** The id of the conversation to go on with; without it a new one begins. */
    const val CONVERSATION = "conversation"
  }
}

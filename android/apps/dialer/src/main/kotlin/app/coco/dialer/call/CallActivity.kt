package app.coco.dialer.call

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.coco.core.ui.CocoTheme
import app.coco.dialer.DialerApp
import app.coco.dialer.DialerBrand
import app.coco.dialer.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ANSWER = "answer"

/** The call, over the lock screen too. It closes itself when there is none any more. */
class CallActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setShowWhenLocked(true)
    setTurnScreenOn(true)
    enableEdgeToEdge()
    if (savedInstanceState == null) answer(intent)
    val data = DialerApp.of(this).data
    // Out of sight nothing on the screen runs, so the last words below wouldn't close it.
    lifecycleScope.launch { Calls.all.collect { if (it.isEmpty() && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finishAndRemoveTask() } }
    setContent {
      CocoTheme(DialerBrand) {
        val calls by Calls.all.collectAsStateWithLifecycle()
        val sound by Calls.sound.collectAsStateWithLifecycle()
        val people by data.people.collectAsStateWithLifecycle()
        // The last one stays for a moment, to say why it ended.
        var last by remember { mutableStateOf(emptyList<OneCall>()) }
        LaunchedEffect(calls) {
          if (calls.isNotEmpty()) last = calls
          else {
            last = last.map { it.copy(phase = Phase.Ended) }
            delay(if (last.any { it.ending != null }) 2_500 else 900)
            finishAndRemoveTask()
          }
        }
        CallScreen(
          calls.ifEmpty { last }, sound, people, Calls, sims = { Calls.sims() },
          onAddCall = {
            // Contacts are behind the lock.
            getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, null)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          },
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    answer(intent)
  }

  private fun answer(intent: Intent) {
    intent.getIntExtra(ANSWER, 0).takeIf { it != 0 }?.let(Calls::answer)
  }

  companion object {
    fun intent(context: Context, answer: Int = 0): Intent = Intent(context, CallActivity::class.java).putExtra(ANSWER, answer)
  }
}

package app.coco.core.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The lock of the app itself: with it on, its screens open only with the fingerprint, face or code that unlocks the phone. It locks once
 * the app was away for [AWAY_MS]: long enough to choose a picture. An app that offers it calls [init] in `Application.onCreate`, puts its
 * screens in a [LockGate] and has the permission USE_BIOMETRIC. Android 10 and later.
 */
object AppLock {
  internal const val AWAY_MS = 30_000L

  private val _on = MutableStateFlow(false)
  private val _locked = MutableStateFlow(false)
  val on: StateFlow<Boolean> = _on.asStateFlow()
  val locked: StateFlow<Boolean> = _locked.asStateFlow()
  private var kv: KeyValueStore? = null
  private var started = 0
  private var leftAt = 0L

  fun init(app: Application) {
    init(SharedPreferencesStore(app, "app_lock"))
    app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
      override fun onActivityStarted(activity: Activity) = shown(SystemClock.elapsedRealtime())
      override fun onActivityStopped(activity: Activity) = gone(SystemClock.elapsedRealtime())
      override fun onActivityCreated(activity: Activity, state: Bundle?) = hideInRecents(activity)
      override fun onActivityResumed(activity: Activity) = hideInRecents(activity)
      override fun onActivityPaused(activity: Activity) {}
      override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
      override fun onActivityDestroyed(activity: Activity) {}
    })
  }

  internal fun init(store: KeyValueStore) {
    kv = store
    _on.value = store.getBoolean("on") == true
    _locked.value = _on.value
    started = 0
  }

  internal fun shown(now: Long) {
    if (started++ == 0 && _on.value && leftAt > 0 && now - leftAt > AWAY_MS) _locked.value = true
  }

  internal fun gone(now: Long) {
    if (--started == 0) leftAt = now
  }

  /** Whether the phone has a lock to open the app with. */
  fun isPossible(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

  fun set(on: Boolean) {
    kv?.putBoolean("on", on)
    _on.value = on
    if (!on) _locked.value = false
  }

  internal fun unlock() { _locked.value = false }

  /** What the app shows stays out of the pictures of the apps opened last. */
  private fun hideInRecents(activity: Activity) {
    if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!_on.value)
  }

  /** Android's own question for the finger, the face or the phone's code. */
  @RequiresApi(29)
  @SuppressLint("MissingPermission") // The app that uses the lock has it.
  fun ask(activity: Activity, appName: String, onYes: () -> Unit) {
    // Without a lock on the phone there is nothing to ask for, and nobody is kept out of their own app.
    if (!isPossible(activity)) return onYes()
    val prompt = BiometricPrompt.Builder(activity).setTitle("Unlock $appName").apply {
      if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
    }.build()
    prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
      override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onYes()
    })
  }
}

/** Shows [content] only while the app isn't locked ([AppLock]); what was open there is kept. [small]: in a card, not a whole screen. */
@Composable
fun LockGate(small: Boolean = false, content: @Composable () -> Unit) {
  val locked by AppLock.locked.collectAsState()
  val kept = rememberSaveableStateHolder()
  if (!locked || Build.VERSION.SDK_INT < 29) return kept.SaveableStateProvider("app") { content() }
  val activity = LocalActivity.current
  val name = CocoTheme.brand.appName
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val ask = { if (activity != null) AppLock.ask(activity, name, AppLock::unlock) }
  LaunchedEffect(Unit) { lifecycle.withResumed { ask() } }
  Column(
    (if (small) Modifier else Modifier.fillMaxSize()).padding(32.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
  ) {
    if (!small) IconTile(Icons.Outlined.Lock)
    Text("$name is locked", style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    PrimaryButton(ask, icon = Icons.Outlined.Fingerprint) { Text("Unlock") }
  }
}

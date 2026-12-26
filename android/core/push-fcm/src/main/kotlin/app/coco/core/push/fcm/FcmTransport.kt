package app.coco.core.push.fcm

import android.content.Context
import android.util.Log
import app.coco.core.push.CocoPush
import app.coco.core.push.PushAvailability
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushStatus
import app.coco.core.push.PushTransport
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Push through Google (Firebase Cloud Messaging). Firebase is started by hand, only when this transport is used, with
 * [FirebaseSettings] (no google-services plugin).
 */
class FcmTransport : PushTransport {
  override val id = "fcm"
  override val title = "Google push"
  override val summary = "Messages come through Google, right away and with the least battery. Google sees that a message arrived, and its text on the way."
  override val rank = 100
  override val skippedAfterCrash = true
  override val status = MutableStateFlow(PushStatus("Off", ok = false))

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Getting and giving up a token don't overlap: signing in right after signing out must not get the old one. */
  private val lock = Mutex()

  override fun availability(context: Context): PushAvailability = when {
    FirebaseSettings.of(context) == null -> PushAvailability.Unavailable("There is no Firebase project for it yet.")
    GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS ->
      PushAvailability.Unavailable("This phone has no working Google Play services.")
    else -> PushAvailability.Available
  }

  override fun start(context: Context) {
    if (!firebase(context)) return
    status.value = PushStatus("On")
  }

  /** This phone's token; null without Firebase settings, or when Google gives none (no Play services, offline). */
  override suspend fun registration(context: Context): PushRegistration? {
    if (!firebase(context)) return null
    return lock.withLock {
      runCatching { PushRegistration(id, FirebaseMessaging.getInstance().token.await()) }
        .onFailure {
          Log.w(TAG, "No FCM token", it)
          status.value = PushStatus("Google gave this phone no address yet. It is asked again when the app starts.", ok = false)
        }
        .getOrNull()
    }
  }

  override fun stop(context: Context) {
    status.value = PushStatus("Off", ok = false)
    if (FirebaseApp.getApps(context).isEmpty()) return
    // Undispatched: the lock is taken before this returns.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      lock.withLock {
        withTimeoutOrNull(10_000) { runCatching { FirebaseMessaging.getInstance().deleteToken().await() } }
      }
    }
  }

  private fun firebase(context: Context): Boolean = runCatching {
    val settings = FirebaseSettings.of(context) ?: return false
    FirebaseApp.getApps(context).firstOrNull()?.let {
      if (it.options.applicationId == settings.appId) return true
      it.delete() // the person changed to another project
    }
    FirebaseApp.initializeApp(
      context,
      FirebaseOptions.Builder().setApplicationId(settings.appId).setApiKey(settings.apiKey).setProjectId(settings.projectId).setGcmSenderId(settings.senderId).build(),
    )
    true
  }.onFailure { Log.e(TAG, "Firebase init failed", it) }.getOrDefault(false)

  private companion object {
    const val TAG = "FcmTransport"
  }
}

/** The FCM service (declared in this module's manifest, merged into every app that has it). */
class CocoMessagingService : FirebaseMessagingService() {
  override fun onMessageReceived(message: RemoteMessage) {
    CocoPush.dispatch(applicationContext, message.data)
  }

  override fun onNewToken(token: String) = CocoPush.registrationChanged(applicationContext, "fcm")
}

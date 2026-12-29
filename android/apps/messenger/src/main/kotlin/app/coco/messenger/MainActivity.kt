package app.coco.messenger

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.auth.OtherAccountsData
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.messenger.data.PrefsStore
import app.coco.core.ui.LocalShamsi
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import app.coco.core.ui.LockGate
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.core.voice.ProvideMicrophone
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.data.Contacts
import app.coco.messenger.sms.HeadlessSmsSendService
import app.coco.messenger.ui.ForSims
import app.coco.messenger.ui.ForSms
import app.coco.messenger.ui.ForSmsApp
import app.coco.messenger.ui.KEPT_HERE
import app.coco.messenger.ui.messengerOnboarding

class MainActivity : ComponentActivity() {
  private var navRequest by mutableStateOf<NavKey?>(null)
  private val onboarding by lazy { messengerOnboarding(applicationContext) }
  private var hadSims = true

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    hadSims = ForSims.granted(this)
    if (savedInstanceState == null) navRequest = navKeyFor(intent)

    setContent {
      CocoTheme(MessengerBrand) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          LifecycleResumeEffect(Unit) { // also back from Android's question for a permission
            Contacts.start(this@MainActivity)
            if (ForSmsApp.granted(this@MainActivity) && ForSms.granted(this@MainActivity)) {
              if (!hadSims && ForSims.granted(this@MainActivity)) CloudSync.registerLines(this@MainActivity)
              CloudSync.syncNow(this@MainActivity)
              CloudSync.checkOutbox(this@MainActivity)
              CloudSync.pullChanges(this@MainActivity)
              CocoPush.start(this@MainActivity) // Android may have refused it while the app was closed
            }
            onPauseOrDispose { hadSims = ForSims.granted(this@MainActivity) }
          }
          UnseenCrashDialog(MessengerBrand.appName)
          NewVersionDialog(MessengerBrand.appName)
          val prefs by PrefsStore.current.collectAsState()
          CompositionLocalProvider(LocalShamsi provides prefs.shamsi) {
            LockGate {
              OnboardingGate(onboarding) {
                ProvideMicrophone({ Cloud.api(this@MainActivity).voice }) { MainNavigation(navRequest, onboarding, onRequestHandled = { navRequest = null }) }
              }
            }
          }
          // Over whichever page somebody signs in on.
          val asked by Cloud.otherAccounts.collectAsStateWithLifecycle()
          asked?.let { OtherAccountsData(KEPT_HERE, it.owner, it.signedInAs, it.unsent, onCancel = it::cancel, onAnswer = it::answer) }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    navKeyFor(intent)?.let { navRequest = it }
  }

  private fun navKeyFor(intent: Intent?): NavKey? {
    intent ?: return null
    val lineId = intent.getIntExtra(EXTRA_LINE_ID, -1)
    if (lineId >= 0) {
      return Chat(lineId, intent.getStringExtra(EXTRA_ADDRESS_KEY).orEmpty(), intent.getStringExtra(EXTRA_ADDRESS).orEmpty())
    }
    if (intent.action == Intent.ACTION_SENDTO || intent.action == Intent.ACTION_SEND) {
      val address = intent.data?.let(HeadlessSmsSendService::addressFromUri) ?: ""
      val body = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
      return NewMessage(address, body)
    }
    return null
  }

  companion object {
    private const val EXTRA_ADDRESS = "address"
    private const val EXTRA_LINE_ID = "lineId"
    private const val EXTRA_ADDRESS_KEY = "addressKey"

    fun openConversationIntent(context: Context, lineId: Int, addressKey: String, address: String): Intent =
      Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_LINE_ID, lineId)
        .putExtra(EXTRA_ADDRESS_KEY, addressKey)
        .putExtra(EXTRA_ADDRESS, address)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
  }
}

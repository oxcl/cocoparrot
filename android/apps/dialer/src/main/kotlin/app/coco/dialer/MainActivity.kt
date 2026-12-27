package app.coco.dialer

import android.content.ContentUris
import android.content.Intent
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.Intents.Insert
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.core.voice.ProvideMicrophone
import app.coco.dialer.call.CallActivity
import app.coco.dialer.call.Calls
import app.coco.dialer.call.Phase
import app.coco.dialer.call.callerName
import app.coco.dialer.call.main
import app.coco.dialer.data.Card
import app.coco.dialer.data.Entry
import app.coco.dialer.data.Labels
import app.coco.dialer.ui.DialerOnboarding
import app.coco.dialer.ui.LocalData
import app.coco.dialer.ui.LocalMessages
import app.coco.dialer.ui.rememberMessages

class MainActivity : ComponentActivity() {
  private var wanted by mutableStateOf<Wanted?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (savedInstanceState == null) wanted = wantedBy(intent)
    val app = DialerApp.of(this)
    setContent {
      CocoTheme(DialerBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(DialerBrand.appName)
          NewVersionDialog(DialerBrand.appName)
          CompositionLocalProvider(LocalData provides app.data, LocalMessages provides rememberMessages()) {
            OnboardingGate(DialerOnboarding) {
              // Reads the contacts and calls; the gate lets nobody here without the permission for it.
              LifecycleResumeEffect(Unit) {
                app.start()
                onPauseOrDispose {}
              }
              val calls by Calls.all.collectAsStateWithLifecycle()
              val people by app.data.people.collectAsStateWithLifecycle()
              val call = calls.filter { it.phase != Phase.Ended }.main()
              Column {
                if (call != null) Surface({ startActivity(CallActivity.intent(this@MainActivity)) }, color = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill) {
                  Text("Back to the call with ${callerName(call, people)}", Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.titleSmall)
                }
                Column(if (call != null) Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars) else Modifier.weight(1f)) {
                  ProvideMicrophone({ app.api.voice }) { MainNavigation(wanted, onShown = { wanted = null }) }
                }
              }
            }
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    wantedBy(intent)?.let { wanted = it }
  }

  private fun wantedBy(intent: Intent): Wanted? {
    val uri = intent.data
    return when (intent.action) {
      Intent.ACTION_DIAL, Intent.ACTION_VIEW -> when {
        uri?.scheme == "tel" -> Wanted.Number(uri.schemeSpecificPart.orEmpty().filter { it.isDigit() || it in "+*#,;" }.take(100))
        intent.action == Intent.ACTION_DIAL || intent.type == CallLog.Calls.CONTENT_TYPE -> Wanted.Recents
        uri?.authority == ContactsContract.AUTHORITY -> runCatching { ContactsContract.Contacts.lookupContact(contentResolver, uri) }.getOrNull()?.let { Wanted.Person(ContentUris.parseId(it)) } ?: Wanted.Contacts
        else -> null
      }
      Intent.ACTION_INSERT -> Wanted.New(cardOf(intent))
      Intent.ACTION_INSERT_OR_EDIT -> Wanted.AddTo(cardOf(intent))
      Intent.ACTION_MAIN -> Wanted.Contacts.takeIf { intent.hasCategory(Intent.CATEGORY_APP_CONTACTS) }
      else -> null
    }
  }

  /** What another app knows of the person to add. */
  private fun cardOf(intent: Intent): Card {
    fun text(key: String) = intent.getCharSequenceExtra(key)?.toString()?.trim()?.ifEmpty { null }
    fun entry(value: String, type: String, labels: Labels) = text(value)?.let { v -> Entry(v, intent.getIntExtra(type, 0).takeIf { it > 0 }?.let { labels.word(it, null) }.orEmpty().ifEmpty { labels.choices.first() }) }
    return Card(
      name = text(Insert.NAME).orEmpty(), company = text(Insert.COMPANY).orEmpty(), notes = text(Insert.NOTES).orEmpty(),
      phones = listOfNotNull(entry(Insert.PHONE, Insert.PHONE_TYPE, Labels.Phones), entry(Insert.SECONDARY_PHONE, Insert.SECONDARY_PHONE_TYPE, Labels.Phones)),
      emails = listOfNotNull(entry(Insert.EMAIL, Insert.EMAIL_TYPE, Labels.Emails)),
    ).tidy()
  }
}

package app.coco.dialer

import android.Manifest
import android.app.role.RoleManager
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.Intents.Insert
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.dialer.call.CallActivity
import app.coco.dialer.call.Phase
import app.coco.dialer.call.Calls
import app.coco.dialer.call.callerName
import app.coco.dialer.call.isPhoneApp
import app.coco.dialer.call.main
import app.coco.dialer.data.Card
import app.coco.dialer.data.Entry
import app.coco.dialer.data.Labels
import app.coco.dialer.ui.LocalData
import app.coco.dialer.ui.LocalMessages
import app.coco.dialer.ui.rememberMessages

private val PERMISSIONS = listOfNotNull(
  Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
  Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 },
).toTypedArray()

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
          var phoneApp by remember { mutableStateOf(isPhoneApp(this)) }
          var allowed by remember { mutableStateOf(app.data.phone.run { canReadContacts && canReadCalls }) }
          // Another phone app may stay the default one: this is asked once, and in Settings.
          var skipped by rememberSaveable { mutableStateOf(false) }
          var refused by rememberSaveable { mutableStateOf(false) }
          var asked by rememberSaveable { mutableStateOf(false) }
          fun look() {
            phoneApp = isPhoneApp(this)
            allowed = app.data.phone.run { canReadContacts && canReadCalls }
            if (allowed) app.start()
          }
          val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            look()
            refused = !phoneApp
          }
          val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            asked = true
            look()
          }
          // Back from the phone's settings.
          LifecycleResumeEffect(Unit) {
            look()
            onPauseOrDispose {}
          }
          val makePhoneApp = { role.launch(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_DIALER)) }
          val openAppPage = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
          when {
            !phoneApp && !skipped && !allowed -> PromptScreen(
              "Your phone app", "${DialerBrand.appName} shows your calls and contacts once it is this phone's default phone app. You can change that at any time in the phone's settings." +
                // Android 15 keeps this from apps that were installed by hand until the person allows it.
                if (refused) "\n\nDid the phone say it is restricted? Open this app's page, touch the three dots at the top, choose “Allow restricted settings”, and come back." else "",
            ) {
              PrimaryButton(makePhoneApp, Modifier.fillMaxWidth()) { Text("Choose ${DialerBrand.appName}") }
              if (refused) SecondaryButton(openAppPage, Modifier.fillMaxWidth()) { Text("Open this app's page") }
              SecondaryButton({ skipped = true }, Modifier.fillMaxWidth()) { Text("Not now") }
            }
            !allowed -> PromptScreen("Contacts and calls", "They are what this app shows. Without them it is empty.") {
              PrimaryButton({ permissions.launch(PERMISSIONS) }, Modifier.fillMaxWidth()) { Text("Allow") }
              // Refused twice, the phone doesn't ask any more.
              if (asked) SecondaryButton(openAppPage, Modifier.fillMaxWidth()) { Text("Open the phone's settings") }
            }
            else -> CompositionLocalProvider(LocalData provides app.data, LocalMessages provides rememberMessages()) {
              val calls by Calls.all.collectAsStateWithLifecycle()
              val people by app.data.people.collectAsStateWithLifecycle()
              val call = calls.filter { it.phase != Phase.Ended }.main()
              Column {
                if (call != null) Surface({ startActivity(CallActivity.intent(this@MainActivity)) }, color = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill) {
                  Text("Back to the call with ${callerName(call, people)}", Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.titleSmall)
                }
                Column(if (call != null) Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars) else Modifier.weight(1f)) {
                  MainNavigation(wanted, onShown = { wanted = null }, onMakePhoneApp = makePhoneApp)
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

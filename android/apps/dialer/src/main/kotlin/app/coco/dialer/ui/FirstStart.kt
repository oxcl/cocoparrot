package app.coco.dialer.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.OwnStep
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.notificationPermission
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.dialer.DialerBrand
import app.coco.dialer.call.isPhoneApp
import app.coco.dialer.call.phoneAppRequest

private val ForContacts = AppPermission(
  Icons.Outlined.Contacts, "Contacts", "To show who is who, and to add and change people.",
  listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS), required = true,
)
private val ForCalls = AppPermission(
  Icons.Outlined.History, "List of calls", "To show your last calls above the keypad. The list never leaves this phone.",
  listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG), required = true,
)
val ForPhone = AppPermission(
  Icons.Outlined.Call, "Phone", "To call with one tap, and to know your SIM cards.",
  listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE),
)
val ForNotifications = notificationPermission("To show who is calling.")

/** Being the phone app, asked for in Settings; at the first start it is a step of its own ([PhoneAppStep]). */
val ForPhoneApp = AppPermission(
  Icons.Outlined.Call, "Being your phone app", "To show who is calling and let you answer." +
    if (Build.VERSION.SDK_INT >= 35) "\n\nDoes the phone say it is restricted? Open this app's page in the phone's settings, touch the three dots at the top and choose “Allow restricted settings”." else "",
  page = ::phoneAppRequest, granted = ::isPhoneApp,
)

/** What Coco Dialer says and asks at its first start. Being the phone app comes with most of the permissions. */
val DialerOnboarding = Onboarding(
  appName = DialerBrand.appName,
  slides = listOf(
    Slide("Calls and contacts together", "One app for both: the keypad with your last calls above it, and your contacts beside it.") {
      SlidePicture(Icons.Outlined.Call, listOf(Icons.Outlined.Contacts, Icons.Outlined.History, Icons.Outlined.Star), it)
    },
    Slide("Anyone in a few keys", "Spell a name on the keypad, 2 6 6 for Ann, or type a part of the number.") {
      SlidePicture(Icons.Outlined.Dialpad, listOf(Icons.Outlined.Search, Icons.Outlined.Person, Icons.Outlined.Favorite), it)
    },
    Slide("Your contacts stay yours", "They are this phone's own contacts, so your other apps see every change. Your list of calls never leaves the phone.") {
      SlidePicture(Icons.Outlined.Lock, listOf(Icons.Outlined.PhoneAndroid, Icons.Outlined.Contacts, Icons.Outlined.Edit), it)
    },
  ),
  own = listOf(OwnStep("phone-app", needed = { !isPhoneApp(it) }) { PhoneAppStep(it) }),
  permissions = listOf(ForContacts, ForCalls, ForPhone, ForNotifications),
  syncs = "your contacts",
)

/** Another app may stay the phone's: Settings offers it again. */
@Composable
private fun PhoneAppStep(onNext: () -> Unit) {
  val context = LocalContext.current
  var refused by rememberSaveable { mutableStateOf(false) }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refused = !isPhoneApp(context) }
  // Back from the question or from the phone's settings.
  LifecycleResumeEffect(Unit) {
    if (isPhoneApp(context)) onNext()
    onPauseOrDispose {}
  }
  PromptScreen(
    "Your phone app", "As this phone's default phone app, ${DialerBrand.appName} shows who is calling and lets you answer. You can change that at any time in the phone's settings." +
      // Android 15 keeps this from apps that were installed by hand until the person allows it.
      if (refused) "\n\nDid the phone say it is restricted? Open this app's page, touch the three dots at the top, choose “Allow restricted settings”, and come back." else "",
  ) {
    PrimaryButton({ ask.launch(phoneAppRequest(context)) }, Modifier.fillMaxWidth()) { Text("Choose ${DialerBrand.appName}") }
    if (refused) SecondaryButton({ context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }, Modifier.fillMaxWidth()) { Text("Open this app's page") }
    SecondaryButton(onNext, Modifier.fillMaxWidth()) { Text("Not now") }
  }
}

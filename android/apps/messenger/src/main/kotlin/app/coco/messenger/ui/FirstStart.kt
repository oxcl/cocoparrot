package app.coco.messenger.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.OwnStep
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.onboarding.appSettings
import app.coco.core.onboarding.notificationPermission
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.messenger.MessengerBrand
import app.coco.messenger.cloud.Cloud

/** What this phone keeps of its own about the conversations, in the questions about it. */
const val KEPT_HERE = "stars, pins, drafts and scheduled messages"

private fun roles(context: Context) = context.getSystemService(RoleManager::class.java)

/** Android gives and keeps texts only through the one app chosen for them. */
val ForSmsApp = AppPermission(
  Icons.Outlined.Sms, "Being your SMS app", "Only the phone's SMS app receives and keeps texts.",
  required = true,
  page = { roles(it).createRequestRoleIntent(RoleManager.ROLE_SMS) },
  granted = { roles(it).isRoleHeld(RoleManager.ROLE_SMS) },
)

/** Comes with being the SMS app, except on Xiaomi and some others. */
val ForSms = AppPermission(
  Icons.Outlined.Forum, "Texts", "To read, receive and send your SMS.",
  listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS),
  required = true,
)

val ForContacts = AppPermission(
  Icons.Outlined.Contacts, "Contacts", "To show names in place of numbers, and find people by name.",
  listOf(Manifest.permission.READ_CONTACTS),
)

/** Each SIM becomes a line of its own. */
val ForSims = AppPermission(
  Icons.Outlined.SimCard, "Phone", "To tell your SIM cards apart when the phone has two.",
  listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS),
)

/** What the choice of notifications is about here, in the question after signing in and on the account page. */
private const val NOTIFICATIONS_ABOUT = "Texts that arrive on this phone always notify you. This is about the rest: " +
  "texts on your other phones, and texts you send from the web through this phone."

/** What Coco Messenger says and asks at its first start. */
fun messengerOnboarding(context: Context) = Onboarding(
  appName = MessengerBrand.appName,
  slides = listOf(
    Slide("All your texts", "A calm inbox for your SMS. Star, pin or archive a conversation, and spam stays out of sight.") {
      SlidePicture(Icons.Outlined.Forum, listOf(Icons.Outlined.Star, Icons.Outlined.PushPin, Icons.Outlined.Archive, Icons.Outlined.Report), it)
    },
    Slide("Found again", "Search every text by its words, by who wrote it or by when. A text you didn't finish waits as a draft.") {
      SlidePicture(Icons.Outlined.Search, listOf(Icons.Outlined.Contacts, Icons.Outlined.Sms, Icons.Outlined.Drafts), it)
    },
    Slide("In your language", "With sync turned on, texts in other languages are translated, and so are your answers.") {
      SlidePicture(Icons.Outlined.Translate, listOf(Icons.Outlined.Forum, Icons.Outlined.Sms, Icons.Outlined.Star), it)
    },
  ),
  own = listOf(OwnStep("sms-app", needed = { !ForSmsApp.granted(it) }) { DefaultSmsScreen(it) }),
  permissions = listOf(ForSmsApp, ForSms, notificationPermission("To tell you when a text arrives."), ForContacts, ForSims),
  syncs = "your messages",
  afterSignIn = { Cloud.connect(context) },
  ai = "translates messages, and finds them by what you mean",
  notifications = NOTIFICATIONS_ABOUT,
)

/**
 * What to do when the phone holds back an app that didn't come from its own store. From Android 13 on that is "restricted settings";
 * some makers have switches of their own besides. Null where nothing is known to be in the way.
 */
private fun blockedNote(maker: String = Build.MANUFACTURER, sdk: Int = Build.VERSION.SDK_INT): String? {
  val restricted = "tap ⋮ at the top and choose “Allow restricted settings”"
  return when (maker.lowercase()) {
    "xiaomi", "redmi", "poco" -> "On Xiaomi, Redmi and POCO phones: open app info, " + (if (sdk >= 33) "$restricted if it is there. Then " else "") + "allow everything about SMS under “App permissions” and “Other permissions”."
    "oppo", "realme", "oneplus", "vivo", "iqoo", "huawei", "honor" -> "If nothing happens, open app info" + (if (sdk >= 33) ", $restricted if it is there," else "") + " and allow SMS under “Permissions”."
    else -> if (sdk >= 33) "If Android says that the setting is restricted, open app info, $restricted." else null
  }
}

@Composable
private fun DefaultSmsScreen(onNext: () -> Unit) {
  val context = LocalContext.current
  val question = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (ForSmsApp.granted(context)) onNext() }
  PromptScreen("Make Coco your SMS app", "To receive and send texts, Coco needs to be your default SMS app.") {
    blockedNote()?.let { NoticeCard("Your phone may block this", text = it, icon = Icons.Outlined.Info) }
    PrimaryButton({ question.launch(ForSmsApp.page!!(context)) }, Modifier.fillMaxWidth()) { Text("Set as default SMS app") }
    SecondaryButton({ context.startActivity(appSettings(context)) }, Modifier.fillMaxWidth()) { Text("Open app info") }
  }
}

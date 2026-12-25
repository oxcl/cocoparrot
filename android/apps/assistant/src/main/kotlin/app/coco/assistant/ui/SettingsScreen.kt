package app.coco.assistant.ui

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.AssistantApp
import app.coco.assistant.AssistantBrand
import app.coco.assistant.BuildConfig
import app.coco.assistant.screen.Screen
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.common.Xiaomi
import app.coco.core.update.AboutSection
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection

/** What the assistant needs to work, and how it should be. [onAccount] opens the Coco account's page. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAccount: () -> Unit) = SettingsScaffold(onBack) {
  val app = LocalContext.current.applicationContext as AssistantApp
  LockScreenNotice()
  PhoneAssistantSection()
  OtherAppsSection(app.screen)
  ChatGptSection()
  InstantSection(app.speech, app.learned)
  VoiceSection(app.settings)
  CocoAccountRow(CocoAuth.account, onClick = onAccount)
  AboutSection(AssistantBrand.appName, BuildConfig.VERSION_NAME)
}

/** On a Xiaomi phone that keeps Coco off the lock screen: says so, and opens the switch. */
@Composable
internal fun LockScreenNotice() {
  val context = LocalContext.current
  var allowed by remember { mutableStateOf(Xiaomi.allows(context, Xiaomi.Switch.LockScreen)) }
  LifecycleResumeEffect(Unit) {
    allowed = Xiaomi.allows(context, Xiaomi.Switch.LockScreen)
    onPauseOrDispose { }
  }
  if (allowed) return
  NoticeCard(
    "Coco can't open on the lock screen",
    text = "Your phone needs your permission for that. Under \"Other permissions\", allow \"Show on Lock screen\".",
    icon = Icons.Outlined.Lock,
    action = "Open the permission",
    onAction = { Xiaomi.openSettings(context) },
  )
}

/** Whether the phone opens Coco as its assistant. Android lets only the user choose that, in its settings. */
@Composable
private fun PhoneAssistantSection() {
  val context = LocalContext.current
  var chosen by remember { mutableStateOf(isPhoneAssistant(context)) }
  LifecycleResumeEffect(Unit) {
    chosen = isPhoneAssistant(context)
    onPauseOrDispose { }
  }
  SettingsSection("Phone's assistant") {
    if (chosen) {
      Text("Coco is this phone's assistant.")
      SettingsNote("Open it like any assistant: swipe up from a bottom corner, or hold the power or home button, depending on the phone.")
    } else {
      Text("Coco isn't this phone's assistant yet.")
      SettingsNote("In the phone's settings choose \"Digital assistant app\" (or \"Default digital assistant app\"), then Coco Assistant.")
    }
    SecondaryButton({ openAssistantSettings(context) }) { Text(if (chosen) "Change" else "Open the phone's settings") }
  }
}

/** The switch for everything that Coco does over and in other apps. Android has it among the accessibility settings. */
@Composable
internal fun OtherAppsSection(screen: Screen) {
  val context = LocalContext.current
  val on = screen.service.collectAsStateWithLifecycle().value != null
  SettingsSection("Other apps") {
    if (on) {
      Text("Coco stays open over other apps, sees the screen when you ask about it, and can use apps for you.")
      SettingsNote("It asks you before it sends, buys or deletes something. What it reads on the screen goes to Cloudflare and OpenAI.")
    } else {
      Text("Coco closes when you open another app, and can't see your screen.")
      SettingsNote("To change that, open the accessibility settings, find Coco Assistant under the installed or downloaded apps, and switch it on.")
    }
    SecondaryButton({ context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(if (on) "Change" else "Open the accessibility settings") }
    if (!on) {
      SettingsNote("If Android says that this setting is restricted: open Coco's page in the phone's settings, tap ⋮ at the top, then \"Allow restricted settings\", and try again.")
      SecondaryButton({ context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("Open Coco's page") }
    }
  }
}

private fun isPhoneAssistant(context: Context) = context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

private fun openAssistantSettings(context: Context) {
  for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)) {
    try {
      return context.startActivity(Intent(action))
    } catch (_: ActivityNotFoundException) {
      // This phone keeps it elsewhere: the next, more general page.
    }
  }
}

package app.coco.assistant.ui

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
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
import app.coco.assistant.AssistantApp
import app.coco.assistant.AssistantBrand
import app.coco.assistant.BuildConfig
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.common.Xiaomi
import app.coco.core.ui.AboutSection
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

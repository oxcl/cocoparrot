package app.coco.dialer.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.common.CocoTime
import app.coco.core.common.Xiaomi
import app.coco.core.ui.AboutSection
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.ui.Tones
import app.coco.dialer.BuildConfig
import app.coco.dialer.DialerBrand
import app.coco.dialer.call.isPhoneApp
import kotlinx.coroutines.launch

/** What keeps a call from being shown: each with the page of the phone's settings that fixes it. */
private data class Hurdles(val notPhoneApp: Boolean, val notifications: Boolean, val fullScreen: Boolean, val xiaomi: Boolean)

private fun hurdles(context: Context): Hurdles {
  val manager = context.getSystemService(NotificationManager::class.java)
  return Hurdles(
    notPhoneApp = !isPhoneApp(context),
    notifications = !manager.areNotificationsEnabled(),
    fullScreen = Build.VERSION.SDK_INT >= 34 && !manager.canUseFullScreenIntent(),
    xiaomi = !Xiaomi.allows(context, Xiaomi.Switch.LockScreen, Xiaomi.Switch.FromBackground),
  )
}

@Composable
fun SettingsScreen(onMakePhoneApp: () -> Unit, onAccount: () -> Unit, onSignIn: () -> Unit, onBack: () -> Unit) {
  val context = LocalContext.current
  var hurdles by remember { mutableStateOf(hurdles(context)) }
  LifecycleResumeEffect(Unit) {
    hurdles = hurdles(context)
    onPauseOrDispose {}
  }
  SettingsScaffold(onBack, snackbarHost = { LocalMessages.current.Host() }) {
    val app = Uri.parse("package:${context.packageName}")
    if (hurdles.notPhoneApp) NoticeCard("Not your phone app", text = "Calls are shown by another app until this one is chosen.", tone = Tones.Amber, icon = Icons.Outlined.Call, action = "Choose ${DialerBrand.appName}", onAction = onMakePhoneApp)
    if (hurdles.notifications) NoticeCard(
      "Incoming calls can't be shown", text = "Notifications are switched off for this app.", tone = Tones.Red, icon = Icons.Outlined.NotificationsOff, action = "Open settings",
    ) { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
    if (hurdles.fullScreen) NoticeCard(
      "Calls don't fill the locked screen", text = "Allow full-screen notifications for this app.", tone = Tones.Amber, icon = Icons.Outlined.LockOpen, action = "Open settings",
    ) { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app)) }
    if (hurdles.xiaomi) NoticeCard(
      "Calls may not show on the locked screen", text = "Xiaomi keeps this off. Switch on “Show on Lock screen” and “Open new windows while running in the background”.",
      tone = Tones.Amber, icon = Icons.Outlined.LockOpen, action = "Open settings",
    ) { Xiaomi.openSettings(context) }
    val signedIn by LocalData.current.signedIn.collectAsStateWithLifecycle()
    SyncSection(signedIn, onSignIn)
    if (signedIn) CocoAccountRow(CocoAuth.account, onClick = onAccount)
    AboutSection(DialerBrand.appName, BuildConfig.VERSION_NAME)
  }
}

@Composable
private fun SyncSection(signedIn: Boolean, onSignIn: () -> Unit) = SettingsSection("Contacts on the web") {
  val data = LocalData.current
  val status by data.status.collectAsStateWithLifecycle()
  if (!signedIn) {
    SettingsNote("Sign in and your contacts are on the web and on your other devices too. What you change in one place changes in all of them.")
    SecondaryButton(onSignIn) { Text("Sign in") }
    return@SettingsSection
  }
  when {
    status.running -> SettingsNote("Syncing…")
    status.error != null -> SettingsNote(status.error!!, error = true)
    status.lastAt > 0 -> SettingsNote("Synced ${CocoTime.short(LocalContext.current, status.lastAt)}")
  }
  SettingsNote("Names, numbers, emails, companies, notes and stars. Pictures and the list of calls stay on this phone.")
  SecondaryButton({ data.scope.launch { data.syncContacts() } }, enabled = !status.running) { Text("Sync now") }
}

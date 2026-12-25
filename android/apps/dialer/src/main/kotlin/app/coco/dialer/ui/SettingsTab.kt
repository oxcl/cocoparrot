package app.coco.dialer.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.common.CocoTime
import app.coco.core.common.Xiaomi
import app.coco.core.update.AboutSection
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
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
fun SettingsTab(paths: Paths) {
  val context = LocalContext.current
  var hurdles by remember { mutableStateOf(hurdles(context)) }
  LifecycleResumeEffect(Unit) {
    hurdles = hurdles(context)
    onPauseOrDispose {}
  }
  SettingsScaffold(onBack = null, snackbarHost = { LocalMessages.current.Host() }) {
    val app = Uri.parse("package:${context.packageName}")
    if (hurdles.notPhoneApp) NoticeCard("Not your phone app", text = "Calls are shown by another app until this one is chosen.", tone = Tones.Amber, icon = Icons.Outlined.Call, action = "Choose ${DialerBrand.appName}", onAction = paths.makePhoneApp)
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
    if (signedIn) {
      SyncSection()
      CocoAccountRow(CocoAuth.account, onClick = paths.account)
    } else SyncRow(paths.signIn)
    AboutSection(DialerBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** In place of the account while there is none. */
@Composable
private fun SyncRow(onClick: () -> Unit) {
  val ended by LocalData.current.ended.collectAsStateWithLifecycle()
  PaddedCard(onClick = onClick) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Column(Modifier.weight(1f)) {
        Text("Sync", style = MaterialTheme.typography.bodyLarge)
        SettingsNote(ended?.let { "Stopped. $it" } ?: "The same contacts on your other devices and on the web, if you like.")
      }
      Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun SyncSection() = SettingsSection("Sync") {
  val data = LocalData.current
  val status by data.status.collectAsStateWithLifecycle()
  when {
    status.running -> SettingsNote("Syncing…")
    status.error != null -> SettingsNote(status.error!!, error = true)
    status.lastAt > 0 -> SettingsNote("Synced ${CocoTime.short(LocalContext.current, status.lastAt)}")
  }
  SettingsNote("Names, numbers, emails, companies, notes and stars. Pictures and the list of calls stay on this phone.")
  SecondaryButton({ data.scope.launch { data.syncContacts() } }, enabled = !status.running) { Text("Sync now") }
}

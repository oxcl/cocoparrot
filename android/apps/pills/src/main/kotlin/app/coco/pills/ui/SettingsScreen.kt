package app.coco.pills.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.SyncRow
import app.coco.core.push.CocoPush
import app.coco.core.handover.openCalendar
import app.coco.core.handover.CalendarBanner
import app.coco.core.handover.CalendarReminders
import app.coco.core.handover.CalendarState
import app.coco.core.update.AboutSection
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.pills.BuildConfig
import app.coco.pills.PillsBrand
import app.coco.pills.data.TestPushResult
import kotlinx.coroutines.launch

/** What a test notification came to; the phones that aren't connected get it when they are. */
fun testText(r: TestPushResult): String {
  fun phones(n: Int) = if (n == 1) "1 phone" else "$n phones"
  return when {
    r.devices == 0 -> "The server doesn't know how to reach this phone yet."
    r.delivered == 0 && r.waiting == 0 -> "The server couldn't reach ${phones(r.devices)}."
    else -> listOfNotNull(
      "Sent to ${r.delivered} of ${phones(r.devices)}. It should arrive in a moment.".takeIf { r.delivered > 0 },
      "${phones(r.waiting)} not connected now: it arrives when the connection is back.".takeIf { r.waiting > 0 },
    ).joinToString(" ")
  }
}

/** The Settings tab. [onAccount] opens the page about the account and sync. */
@Composable
fun SettingsScreen(account: AccountState, onAccount: () -> Unit) {
  val context = LocalContext.current
  SettingsScaffold(onBack = null) {
    val calendar by CalendarReminders.state.collectAsStateWithLifecycle()
    SettingsSection("Reminders") {
      CalendarBanner(download = BuildConfig.CALENDAR_DOWNLOAD)
      SettingsNote("Coco Calendar rings your reminders. Its settings have the test alarm and what your phone must allow.")
      if (calendar != CalendarState.MISSING) SecondaryButton(onClick = { openCalendar(context) }) { Text("Open Coco Calendar") }
    }
    if (account is AccountState.SignedIn) SyncSettings()
    SyncRow(CocoAuth.account, "your pills", onSetUp = onAccount, onAccount = onAccount)
    AboutSection(PillsBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** What there is to set only with an account: what reaches this phone from the others. */
@Composable
private fun SyncSettings() {
  val app = app(LocalContext.current)
  val scope = rememberCoroutineScope()
  var syncNote by remember { mutableStateOf<String?>(null) }
  var testNote by remember { mutableStateOf<String?>(null) }
  val choice by CocoPush.choice.collectAsStateWithLifecycle()
  fun test() {
    testNote = "Sending…"
    scope.launch {
      testNote = runCatching {
        app.registration.register()
        testText(app.api.testPush())
      }.getOrElse { it.message ?: "Couldn't reach the server" }
    }
  }
  // Only this shows a notification of Pills' own, so only here Android's permission is asked for.
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
    if (allowed) test() else testNote = "Android doesn't let Coco Pills show notifications. You can allow it in the phone's settings."
  }
  if (choice != "none") SettingsSection("Test") {
    SecondaryButton(onClick = {
      if (NotificationManagerCompat.from(app).areNotificationsEnabled()) test()
      else if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
      else testNote = "Notifications of Coco Pills are turned off in the phone's settings."
    }) { Text("Send a test notification") }
    testNote?.let { SettingsNote(it) }
  }
  SettingsSection("Sync") {
    SecondaryButton(onClick = {
      syncNote = "Syncing…"
      scope.launch {
        syncNote = runCatching { app.sync.sync(); CalendarReminders.publish(); "Synced" }.getOrElse { it.message ?: "Couldn't reach the server" }
      }
    }) { Text("Sync now") }
    syncNote?.let { SettingsNote(it) }
  }
}

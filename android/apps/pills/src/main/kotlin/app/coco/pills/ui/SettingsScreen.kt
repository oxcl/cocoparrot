package app.coco.pills.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoAuth
import app.coco.core.push.CocoPush
import app.coco.core.handover.openCalendar
import app.coco.core.handover.CalendarBanner
import app.coco.core.handover.CalendarReminders
import app.coco.core.handover.CalendarState
import app.coco.core.update.AboutSection
import app.coco.core.ui.NotificationSettingsSection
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

/** What the choice of notifications is about here, in the first-start screen and in Settings. */
const val NOTIFICATIONS_ABOUT = "Coco Calendar rings your pill reminders on this phone whichever you choose. This only brings what you " +
  "changed on your other devices and the web, so a dose you answered there stops ringing here."

/** The Settings tab. [onAccount] opens the Coco account's page, or the sign-in while there is none. */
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
    if (account is AccountState.SignedOut) SyncRow(account, onAccount)
    else AccountSettings(onAccount)
    AboutSection(PillsBrand.appName, BuildConfig.VERSION_NAME)
  }
}

/** What there is to set only with an account: what reaches this phone from the others. */
@Composable
private fun AccountSettings(onAccount: () -> Unit) {
  val app = app(LocalContext.current)
  val scope = rememberCoroutineScope()
  var syncNote by remember { mutableStateOf<String?>(null) }
  var testNote by remember { mutableStateOf<String?>(null) }
  val choice by CocoPush.choice.collectAsStateWithLifecycle()
  NotificationSettingsSection(NOTIFICATIONS_ABOUT)
  if (choice != "none") SettingsSection("Test") {
    SecondaryButton(onClick = {
      testNote = "Sending…"
      scope.launch {
        testNote = runCatching {
          app.registration.register()
          val r = app.api.testPush()
          testText(r)
        }.getOrElse { it.message ?: "Couldn't reach the server" }
      }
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
  CocoAccountRow(CocoAuth.account, onClick = onAccount)
}

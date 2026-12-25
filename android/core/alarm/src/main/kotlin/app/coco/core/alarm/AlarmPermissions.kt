package app.coco.core.alarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.core.common.Xiaomi
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.Tones

/** One thing the phone must allow for alarms to work. [AlarmSetupActivity] goes through them in this order. */
internal enum class AlarmNeed(
  val title: String,
  val text: String,
  /** Only a loud alarm needs it. */
  val loud: Boolean = false,
  /** One of Xiaomi's own switches. */
  val xiaomi: Boolean = false,
  /** Null: the phone doesn't say. */
  private val check: (Context) -> Boolean?,
  val open: (Context) -> Unit,
) {
  NOTIFICATIONS("Notifications", "Without them nothing can remind you.", check = { NotificationManagerCompat.from(it).areNotificationsEnabled() }, open = {
    go(it, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, it.packageName))
  }),
  EXACT("Alarms at the exact time", "Switch on \"Alarms & reminders\", or reminders come late.", check = AlarmPermissions::canSetExact, open = {
    if (Build.VERSION.SDK_INT >= 31) go(it, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, appUri(it)))
  }),
  AUTOSTART(
    "Autostart", "Find the app in the list and switch it on. Without it your phone may not wake the app for an alarm.",
    xiaomi = true, check = { Xiaomi.isOn(it, Xiaomi.Switch.Autostart) }, open = Xiaomi::openAutostart,
  ),
  BATTERY("Run without battery limits", "Allow it, or your phone may put the app to sleep and drop its alarms.", check = {
    it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName)
  }, open = @SuppressLint("BatteryLife") {
    go(it, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri(it)))
  }),
  XIAOMI_BATTERY("No battery restrictions", "Your phone has a second battery setting of its own. Choose \"No restrictions\".", xiaomi = true, check = { null }, open = Xiaomi::openBattery),
  FULL_SCREEN("Over the lock screen", "Allow full-screen notifications, so a loud alarm opens on the locked phone.", loud = true, check = {
    Build.VERSION.SDK_INT < 34 || NotificationManagerCompat.from(it).canUseFullScreenIntent()
  }, open = {
    if (Build.VERSION.SDK_INT >= 34) go(it, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, appUri(it)))
  }),
  OVER_APPS("Over other apps", "Switch on \"Display over other apps\", so a loud alarm opens while you use the phone.", loud = true, check = { Settings.canDrawOverlays(it) }, open = {
    go(it, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri(it)))
  }),
  XIAOMI_SCREEN(
    "Open by itself", "Allow \"Show on Lock screen\" and \"Open new windows while running in the background\".",
    loud = true, xiaomi = true, check = { Xiaomi.isOn(it, Xiaomi.Switch.FromBackground, Xiaomi.Switch.LockScreen) }, open = Xiaomi::openSettings,
  ),
  VOLUME("Alarm volume", "It is at zero: turn it up, or a loud alarm only vibrates.", loud = true, check = {
    it.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) > 0
  }, open = { go(it, Intent(Settings.ACTION_SOUND_SETTINGS)) }),
  ;

  /** Nothing to do for it: it is allowed, isn't there on this phone, or the person said so where the phone can't be trusted to. */
  fun fine(context: Context): Boolean = (xiaomi && !Xiaomi.isMaker) || check(context) == true || (xiaomi && prefs(context).getBoolean(name, false))

  /** The person says that it is on. */
  fun confirm(context: Context) = prefs(context).edit().putBoolean(name, true).apply()

  companion object {
    private fun prefs(context: Context) = context.getSharedPreferences("alarm-needs", Context.MODE_PRIVATE)

    fun missing(context: Context, loud: Boolean = true) = entries.filter { (loud || !it.loud) && !it.fine(context) }

    /** True the first time only. */
    fun firstTime(context: Context) = !prefs(context).getBoolean("shown", false).also { prefs(context).edit().putBoolean("shown", true).apply() }
  }
}

private fun appUri(context: Context) = Uri.parse("package:${context.packageName}")

private fun go(context: Context, intent: Intent) = try {
  context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
} catch (_: ActivityNotFoundException) {
  context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

object AlarmPermissions {
  /** Whether the phone allows everything reminders need, and what [loud] alarms need too. */
  fun ready(context: Context, loud: Boolean): Boolean = AlarmNeed.missing(context, loud).isEmpty()

  /** Whether the phone lets this app set exact alarms (some phones do not grant it by themselves). */
  fun canSetExact(context: Context): Boolean =
    Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
}

/** Once the person is signed in: asks for notifications, then opens [AlarmSetupActivity] (once) if anything is missing. */
@Composable
fun AskAlarmPermissions() {
  val context = LocalContext.current
  var asked by rememberSaveable { mutableStateOf(false) }
  val guide = { if (AlarmNeed.missing(context).isNotEmpty() && AlarmNeed.firstTime(context)) AlarmSetupActivity.open(context) }
  val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { guide() }
  LaunchedEffect(Unit) {
    if (asked) return@LaunchedEffect
    asked = true
    if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else guide()
  }
}

/** [check], looked at again whenever the person comes back to the screen (from the settings, say). */
@Composable
internal fun <T> rememberChecked(check: (Context) -> T): T {
  val context = LocalContext.current
  var value by remember { mutableStateOf(check(context)) }
  LifecycleResumeEffect(Unit) {
    value = check(context)
    onPauseOrDispose {}
  }
  return value
}

/** Shown while the phone doesn't allow what reminders need, and what [loud] alarms need if the app has any now. */
@Composable
fun AlarmBanner(modifier: Modifier = Modifier, loud: Boolean = false) {
  val context = LocalContext.current
  val missing = rememberChecked { AlarmNeed.missing(it) }.filter { loud || !it.loud }
  if (missing.isEmpty()) return
  NoticeCard(
    "Alarms may not ring", modifier,
    text = if (missing.size == 1) "Your phone has a setting to change: ${missing.single().title}." else "Your phone has ${missing.size} settings to change.",
    tone = Tones.Red, icon = Icons.Outlined.Alarm, action = "Set it up", onAction = { AlarmSetupActivity.open(context) },
  )
}

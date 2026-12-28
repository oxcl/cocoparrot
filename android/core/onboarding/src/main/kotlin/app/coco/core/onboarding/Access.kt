package app.coco.core.onboarding

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.core.ui.AccessSheet

/**
 * For what the person just touched and [permission] is needed for, any time after the first start. The returned function runs
 * [onGranted] at once when it is allowed. Else a sheet says [why]; after OK comes Android's question or its settings, and once it
 * is allowed [onGranted] goes on by itself. Declined, nothing happens until they touch it again.
 */
@Composable
fun rememberAccess(permission: AppPermission, why: String = permission.why, onGranted: () -> Unit = {}): () -> Unit {
  val context = LocalContext.current
  val go by rememberUpdatedState(onGranted)
  var asking by rememberSaveable { mutableStateOf(false) }
  if (asking) AskAccess(permission, why) { allowed ->
    asking = false
    if (allowed) go()
  }
  return { if (permission.granted(context)) go() else asking = true }
}

/** Notifications, the same in every app: Android asks for them from version 13 on, before that they are a switch in its settings. */
fun notificationPermission(why: String, required: Boolean = false, needed: () -> Boolean = { true }) = AppPermission(
  Icons.Outlined.Notifications, "Notifications", why,
  names = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
  required = required,
  page = if (Build.VERSION.SDK_INT >= 33) null else ::notificationSettings,
  needed = needed,
  granted = { NotificationManagerCompat.from(it).areNotificationsEnabled() },
)

/** For an app whose reminders Coco Cloud rings: it posts them in the app's name only when the app may show notifications (docs/SHARED.md §11). */
val ForReminders = notificationPermission("So reminders come from this app, with its own icon. Without it they still ring, but they show as Coco Cloud's.")

/** The sheet and what follows it. [onClose] hears once whether it is allowed now. */
@Composable
internal fun AskAccess(permission: AppPermission, why: String = permission.why, onClose: (allowed: Boolean) -> Unit) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  var closed by remember { mutableStateOf(false) }
  fun close(allowed: Boolean) {
    if (closed) return // the answer and the return to the app both tell
    closed = true
    onClose(allowed)
  }
  val question = rememberQuestion(permission, ::close)
  // Back from a page: allowed there, or the sheet stays to try again.
  LifecycleResumeEffect(Unit) {
    if (permission.granted(context)) close(true)
    onPauseOrDispose {}
  }

  AccessSheet(
    permission.icon,
    "Allow ${permission.inSentence}?",
    if (question.silent) "$why\n\nAndroid doesn't ask for this any more. Open its settings for this app and allow it there${if (permission.isNotifications) "" else ", under Permissions"}." else why,
    if (question.silent || (permission.names.isEmpty() && permission.page == null)) "Open settings" else "OK",
    onAllow = question.ask,
    onDismiss = { close(false) },
  )
}

/** Android's question for one permission. [silent]: Android doesn't ask any more, so [ask] opens its settings. */
internal class Question(val silent: Boolean, val ask: () -> Unit)

/**
 * [onAnswer] hears what they said to Android. What is allowed on a page of the settings shows when the app is back: whoever uses
 * this looks again then.
 */
@Composable
internal fun rememberQuestion(permission: AppPermission, onAnswer: (allowed: Boolean) -> Unit): Question {
  val context = LocalContext.current
  val activity = LocalActivity.current
  // Android asks twice at most, and then answers "no" by itself.
  var silent by rememberSaveable { mutableStateOf(false) }
  // Whether they said no once: Android tells only this, not whether it will ask.
  fun refusedOnce() = permission.names.any { activity?.shouldShowRequestPermissionRationale(it) == true }
  var before by rememberSaveable { mutableStateOf(false) }
  val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    when {
      permission.granted(context) -> onAnswer(true)
      before || refusedOnce() -> onAnswer(false) // they were asked, and said no
      else -> silent = true
    }
  }
  // For a result, as the question for a role (the phone app, the SMS app) works only so.
  val page = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
  return Question(silent) {
    if (permission.names.isNotEmpty() && !silent) {
      before = refusedOnce()
      question.launch(permission.names.toTypedArray())
    } else {
      try {
        page.launch(permission.page?.invoke(context) ?: permission.settings(context))
      } catch (_: ActivityNotFoundException) {
        page.launch(appSettings(context)) // a phone without this page
      }
    }
  }
}

/** What tells whether this was asked before; one that asks for more than it did is new. */
internal val AppPermission.id get() = names.ifEmpty { listOf(title) }.joinToString(",")

/** The title within a sentence: "contacts", but "SMS" as it is. */
internal val AppPermission.inSentence get() = if (title.getOrNull(1)?.isUpperCase() == true) title else title.replaceFirstChar(Char::lowercase)

private val AppPermission.isNotifications get() = names == listOf(Manifest.permission.POST_NOTIFICATIONS)

private fun AppPermission.settings(context: Context) = if (isNotifications) notificationSettings(context) else appSettings(context)

/** Android's page about this app: "App info". */
fun appSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

private fun notificationSettings(context: Context) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

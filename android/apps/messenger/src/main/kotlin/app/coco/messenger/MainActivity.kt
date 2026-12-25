package app.coco.messenger

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation3.runtime.NavKey
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.NotificationSetupScreen
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.data.Contacts
import app.coco.messenger.sms.HeadlessSmsSendService
import app.coco.messenger.ui.screens.DefaultSmsScreen
import app.coco.messenger.ui.screens.NOTIFICATIONS_ABOUT
import app.coco.messenger.ui.screens.SmsPermissionScreen

class MainActivity : ComponentActivity() {
  private var navRequest by mutableStateOf<NavKey?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (savedInstanceState == null) navRequest = navKeyFor(intent)

    setContent {
      CocoTheme(MessengerBrand) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          var isDefault by remember { mutableStateOf(isDefaultSmsApp()) }
          var hasPermissions by remember { mutableStateOf(hasSmsPermissions()) }
          var askedPermissions by remember { mutableStateOf(false) }
          LifecycleResumeEffect(Unit) {
            isDefault = isDefaultSmsApp()
            hasPermissions = hasSmsPermissions()
            Contacts.start(this@MainActivity)
            if (isDefault && hasPermissions) {
              CloudSync.syncNow(this@MainActivity)
              CloudSync.checkOutbox(this@MainActivity)
              CloudSync.pullChanges(this@MainActivity)
              CocoPush.start(this@MainActivity) // Android may have refused it while the app was closed
            }
            onPauseOrDispose {}
          }
          val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            isDefault = isDefaultSmsApp()
          }
          var notificationsChosen by remember { mutableStateOf(CocoPush.choice.value != null) }
          UnseenCrashDialog(MessengerBrand.appName)
          NewVersionDialog(MessengerBrand.appName)
          // Optional: the contacts, for names instead of numbers, and SIM details, so each SIM becomes its own line. Asked
          // once, after notifications.
          val optionalPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPhonePermission()) CloudSync.registerLines(this@MainActivity)
          }
          val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            val prefs = getSharedPreferences("ui", MODE_PRIVATE)
            val missing = OPTIONAL_PERMISSIONS.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (!prefs.getBoolean("askedOptional", false) && missing.isNotEmpty()) {
              prefs.edit().putBoolean("askedOptional", true).apply()
              optionalPermissions.launch(missing.toTypedArray())
            }
          }
          val smsPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            askedPermissions = true
            hasPermissions = hasSmsPermissions()
          }

          if (!isDefault) {
            DefaultSmsScreen(onMakeDefault = {
              roleLauncher.launch(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_SMS))
            })
          } else if (!hasPermissions) {
            SmsPermissionScreen(
              askedBefore = askedPermissions,
              onRequest = { smsPermissions.launch(SMS_PERMISSIONS) },
              onOpenSettings = {
                startActivity(
                  Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                )
              },
            )
          } else if (!notificationsChosen) {
            NotificationSetupScreen(NOTIFICATIONS_ABOUT, onDone = { notificationsChosen = true })
          } else {
            LaunchedEffect(Unit) {
              notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            MainNavigation(navRequest, onRequestHandled = { navRequest = null })
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    navKeyFor(intent)?.let { navRequest = it }
  }

  private fun hasSmsPermissions(): Boolean =
    SMS_PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

  private fun hasPhonePermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

  private fun isDefaultSmsApp(): Boolean = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS)

  private fun navKeyFor(intent: Intent?): NavKey? {
    intent ?: return null
    val lineId = intent.getIntExtra(EXTRA_LINE_ID, -1)
    if (lineId >= 0) {
      return CloudThread(lineId, intent.getStringExtra(EXTRA_ADDRESS_KEY).orEmpty(), intent.getStringExtra(EXTRA_ADDRESS).orEmpty())
    }
    val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1)
    if (threadId >= 0) return Thread(threadId, intent.getStringExtra(EXTRA_ADDRESS) ?: "")
    if (intent.action == Intent.ACTION_SENDTO || intent.action == Intent.ACTION_SEND) {
      val address = intent.data?.let(HeadlessSmsSendService::addressFromUri) ?: ""
      val body = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
      return NewMessage(address, body)
    }
    return null
  }

  companion object {
    private val SMS_PERMISSIONS = arrayOf(
      Manifest.permission.READ_SMS,
      Manifest.permission.SEND_SMS,
      Manifest.permission.RECEIVE_SMS,
    )
    private val OPTIONAL_PERMISSIONS = listOf(
      Manifest.permission.READ_CONTACTS,
      Manifest.permission.READ_PHONE_STATE,
      Manifest.permission.READ_PHONE_NUMBERS,
    )
    private const val EXTRA_THREAD_ID = "threadId"
    private const val EXTRA_ADDRESS = "address"
    private const val EXTRA_LINE_ID = "lineId"
    private const val EXTRA_ADDRESS_KEY = "addressKey"

    fun openConversationIntent(context: Context, lineId: Int, addressKey: String, address: String): Intent =
      Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_LINE_ID, lineId)
        .putExtra(EXTRA_ADDRESS_KEY, addressKey)
        .putExtra(EXTRA_ADDRESS, address)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun openThreadIntent(context: Context, threadId: Long, address: String): Intent =
      Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_THREAD_ID, threadId)
        .putExtra(EXTRA_ADDRESS, address)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
  }
}

package app.coco.core.common

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * The switches that Xiaomi's phones have beside Android's own, under "Other permissions" of an app. They are off for every app
 * that is installed by hand, and nothing tells the app: its screen just doesn't show.
 */
object Xiaomi {
  enum class Switch(internal val op: Int) {
    /** "Show on Lock screen". */
    LockScreen(10020),

    /** "Open new windows while running in the background". */
    FromBackground(10021),

    /** "Autostart". Off, the phone starts the app for nothing but a tap: no alarm, and nothing after a restart. */
    Autostart(10008),
  }

  val isMaker: Boolean get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

  /** Whether all [switches] are on. Also true on every other maker's phone, and where it can't be asked. */
  fun allows(context: Context, vararg switches: Switch): Boolean = !isMaker || isOn(context, *switches) != false

  /** Whether all [switches] are on; null when this version of the phone doesn't say. */
  fun isOn(context: Context, vararg switches: Switch): Boolean? =
    try {
      val check = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)
      val ops = context.getSystemService(AppOpsManager::class.java)
      switches.all { check.invoke(ops, it.op, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED }
    } catch (_: Exception) {
      null
    }

  /** The page with the switches for screens. */
  fun openSettings(context: Context) =
    openOr(context, Intent("miui.intent.action.APP_PERM_EDITOR").setPackage("com.miui.securitycenter").putExtra("extra_pkgname", context.packageName))

  /** The list of apps with their Autostart switches. */
  fun openAutostart(context: Context) =
    openOr(context, Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))

  /** The app's battery page: "No restrictions" and the stricter ones. */
  fun openBattery(context: Context) = openOr(
    context,
    Intent().setClassName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
      .putExtra("package_name", context.packageName).putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager).toString()),
  )

  /** [page], or this app's page in the phone's settings if there is no such page. */
  private fun openOr(context: Context, page: Intent) = try {
    open(context, page)
  } catch (_: Exception) {
    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
  }

  private fun open(context: Context, intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

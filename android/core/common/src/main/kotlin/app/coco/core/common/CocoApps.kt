package app.coco.core.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.security.MessageDigest

/** The Coco apps on one phone talking to each other. */
object CocoApps {
  /** Where to get Coco Hub, the app the others rely on (docs/coco/PLAN.md). */
  fun hubDownload() = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/oxcl/cocoparrot/releases/download/coco/coco.apk"))

  fun getHub(from: Context) = try {
    from.startActivity(hubDownload())
  } catch (_: ActivityNotFoundException) {
    // No browser on this phone.
  }

  /**
   * Whether [packageName] is signed with the key this app is signed with now. Both sides of a call check it: an app that
   * only claims to be Coco's gets nothing and is told nothing.
   */
  fun isOurs(context: Context, packageName: String): Boolean {
    val pm = context.packageManager
    val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return false
    val key = own.apkContentsSigners?.singleOrNull() ?: return false
    val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    return pm.hasSigningCertificate(packageName, digest, PackageManager.CERT_INPUT_SHA256)
  }
}

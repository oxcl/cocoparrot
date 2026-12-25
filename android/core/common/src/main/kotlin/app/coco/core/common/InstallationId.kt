package app.coco.core.common

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import java.io.File
import java.util.UUID

/**
 * How a Coco server tells this phone apart across sign-ins (`installationId` when registering for push):
 * signing in again updates the same device instead of adding a duplicate.
 *
 * It is Android's ANDROID_ID: 16 hex characters, fixed per app-signing key, user and phone (a factory reset changes
 * it). If a phone ever has none, a random id is made once and kept in no-backup storage, so a backup restored onto
 * another phone can't make two phones look like one.
 */
class InstallationId(private val androidId: () -> String?, private val fallbackFile: File) {
  fun get(): String {
    androidId()?.takeIf(::isValid)?.let { return it }
    synchronized(this) {
      runCatching { fallbackFile.readText().trim() }.getOrNull()?.takeIf(::isValid)?.let { return it }
      val id = UUID.randomUUID().toString().replace("-", "")
      fallbackFile.parentFile?.mkdirs()
      fallbackFile.writeText(id)
      return id
    }
  }

  companion object {
    /** What the server accepts: 16–128 characters of letters, digits, `_` and `-`. */
    private val FORMAT = Regex("[A-Za-z0-9_-]{16,128}")

    fun isValid(id: String): Boolean = FORMAT.matches(id)

    @SuppressLint("HardwareIds") // the per-app ANDROID_ID is exactly the stable per-installation id this needs
    fun of(context: Context): String {
      val app = context.applicationContext
      return InstallationId(
        androidId = { Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID) },
        fallbackFile = File(app.noBackupFilesDir, "installation_id"),
      ).get()
    }
  }
}

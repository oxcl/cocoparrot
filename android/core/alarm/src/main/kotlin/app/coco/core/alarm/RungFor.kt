package app.coco.core.alarm

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap

/**
 * Another app that something is rung for, so that its notification is that app's, or at least looks like it ([Poster], docs/SHARED.md §11). [smallIcon]
 * is a white shape, for the status bar; [icon] is the app's own, for the phones that show the ringing app's instead.
 */
class RungFor(val packageName: String, val name: String, val smallIcon: Bitmap?, val icon: Bitmap?) {
  companion object {
    /** In the app's manifest, on `<application>`: the drawable for the status bar. */
    const val SMALL_ICON = "app.coco.notification_icon"

    /** Null when [packageName] isn't on this phone. Read each time: an update of that app may bring new icons. */
    fun of(context: Context, packageName: String): RungFor? {
      val pm = context.packageManager
      val app = try {
        pm.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
      } catch (_: PackageManager.NameNotFoundException) {
        return null
      }
      val res = context.resources
      val small = (24 * res.displayMetrics.density).toInt().coerceAtLeast(1)
      val large = res.getDimensionPixelSize(android.R.dimen.notification_large_icon_width).coerceAtLeast(1)
      return RungFor(
        packageName = packageName,
        name = pm.getApplicationLabel(app).toString(),
        smallIcon = app.metaData?.getInt(SMALL_ICON)?.takeIf { it != 0 }?.let { id -> picture(small) { pm.getDrawable(packageName, id, app) } },
        icon = picture(large) { pm.getApplicationIcon(app) },
      )
    }

    /** Null when it can't be drawn (the app is being updated, say): what is due must ring all the same. */
    private fun picture(size: Int, load: () -> Drawable?): Bitmap? = try {
      load()?.toBitmap(size, size)
    } catch (_: Exception) {
      null
    }
  }
}

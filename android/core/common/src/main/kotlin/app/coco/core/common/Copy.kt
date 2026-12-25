package app.coco.core.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/** Puts [text] (a one-time code, an address) on the clipboard and says so. */
fun copyToClipboard(context: Context, text: String) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(text, text))
  if (Build.VERSION.SDK_INT < 33) { // 13+ confirms it itself
    Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, "Copied $text", Toast.LENGTH_SHORT).show() }
  }
}

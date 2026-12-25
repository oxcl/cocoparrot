package app.coco.core.common

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Saves uncaught crashes to app storage, so the next launch can show them (with a Copy button, see core:ui
 * CrashDialog) and, where the product has an endpoint for it, upload them. Install it first thing in
 * Application.attachBaseContext so even startup crashes are recorded.
 */
object CrashReporter {
  @Volatile private var header: String = ""
  private val TEXT = Regex("[\\x20-\\x7e]{6,}")

  private fun dir(context: Context) = File(context.filesDir, "crashes").apply { mkdirs() }

  /** [appLabel] and the version go at the top of each report ("Coco Mail 0.1.42 (42)"). */
  fun install(context: Context, appLabel: String, versionName: String, versionCode: Int) {
    header = "$appLabel $versionName ($versionCode)"
    val app = context.applicationContext ?: context
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
      runCatching { save(app, thread, error) }
      previous?.uncaughtException(thread, error)
    }
  }

  /** A crash in native code (WebRTC, SQLite) kills the process before anything here runs: Android tells about it afterwards. */
  @RequiresApi(30)
  private fun saveNativeCrash(context: Context) {
    val prefs = SharedPreferencesStore(context, "crash")
    val exit = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 5)
      .firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE } ?: return
    if (prefs.getString("lastNative") == exit.timestamp.toString()) return
    prefs.putString("lastNative", exit.timestamp.toString())
    // Android 12 and later give the tombstone, a binary file: its texts hold the reason and the names of the functions.
    val texts = exit.traceInputStream?.use { TEXT.findAll(it.readBytes().toString(Charsets.ISO_8859_1)).joinToString("\n") { m -> m.value } }
    File(dir(context), "${exit.timestamp}.txt").writeText(report(header, "native code", "${exit.description}\n${texts.orEmpty()}"))
  }

  /** A failure the app survived (a reminder that could not be shown): saved like a crash, so the next launch shows it. */
  fun record(context: Context, error: Throwable) {
    runCatching { save(context.applicationContext ?: context, Thread.currentThread(), error) }
  }

  private fun save(context: Context, thread: Thread, error: Throwable) {
    File(dir(context), "${System.currentTimeMillis()}.txt").writeText(report(header, thread.name, error))
  }

  /** The text of one report (public for tests). */
  fun report(header: String, threadName: String, error: Throwable): String =
    report(header, threadName, StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString())

  private fun report(header: String, threadName: String, trace: String): String =
    buildString {
      appendLine(header)
      appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
      appendLine("Thread: $threadName")
      appendLine()
      append(trace.take(60_000))
    }

  /** Newest crash not yet shown to the user, if any; marks it shown. */
  fun takeUnseen(context: Context): String? {
    if (Build.VERSION.SDK_INT >= 30) runCatching { saveNativeCrash(context) }
    val prefs = SharedPreferencesStore(context, "crash")
    val newest = dir(context).listFiles()?.filter { it.name.endsWith(".txt") }?.maxByOrNull { it.name } ?: return null
    if (prefs.getString("lastShown") == newest.name) return null
    prefs.putString("lastShown", newest.name)
    return newest.readText()
  }

  /** True if the app crashed within [windowMs]: start in safe mode (skip optional startup work such as Firebase). */
  fun crashedRecently(context: Context, windowMs: Long = 5 * 60_000): Boolean {
    val newest = dir(context).listFiles()?.filter { it.name.endsWith(".txt") }
      ?.maxOfOrNull { it.name.removeSuffix(".txt").toLongOrNull() ?: 0 } ?: return false
    return System.currentTimeMillis() - newest < windowMs
  }

  /** Crash files not yet uploaded, oldest first (for products with an upload endpoint). */
  fun pending(context: Context): List<File> =
    dir(context).listFiles()?.filter { it.name.endsWith(".txt") && !File(it.path + ".sent").exists() }?.sortedBy { it.name }.orEmpty()

  fun markUploaded(file: File) {
    File(file.path + ".sent").createNewFile()
    // Keep only the 10 newest crash files.
    file.parentFile?.listFiles()?.filter { it.name.endsWith(".txt") }?.sortedByDescending { it.name }?.drop(10)?.forEach {
      it.delete()
      File(it.path + ".sent").delete()
    }
  }
}

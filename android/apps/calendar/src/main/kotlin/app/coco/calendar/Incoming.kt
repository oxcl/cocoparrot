package app.coco.calendar

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.coco.calendar.core.Occurrence
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Zones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** What another app, a link or a notification asked this app to show. Waits in `CalendarApp.incoming` until a screen takes it. */
sealed interface Incoming {
  /** An event, series or replacing row [id]; [at] is the occurrence's start, null for the next one. See `Agenda.find`. */
  data class OpenEvent(val id: String, val at: String?) : Incoming

  /** [day] is a day number. */
  data class OpenDate(val day: Long) : Incoming

  /** An .ics file's text, for the import preview (`CalendarApi.parseIcs`). Untrusted: nothing is stored without a tap. */
  data class ImportIcs(val ics: String) : Incoming

  /** It could not be read; [message] is for the person. */
  data class Problem(val message: String) : Incoming
}

/** The app's own links: `cococalendar://event/<id>?at=<occurrence start>` and `cococalendar://date/<YYYY-MM-DD>`. */
object CalendarLinks {
  const val SCHEME = "cococalendar"

  fun event(o: Occurrence): Uri =
    Uri.Builder().scheme(SCHEME).authority("event").appendPath(o.eventId).apply { if (o.series != null) appendQueryParameter("at", o.start) }.build()

  /** Opens the event in this app. */
  fun openEvent(context: Context, o: Occurrence): Intent =
    Intent(Intent.ACTION_VIEW, event(o), context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

  internal fun parse(link: Uri): Incoming? {
    val value = link.pathSegments.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return when (link.host) {
      "event" -> Incoming.OpenEvent(value, link.getQueryParameter("at"))
      // A date that doesn't exist (31 February) would come back as another one.
      "date" -> if (CalDate.parseIso(value) == null) null else Zones.dayOf(value).takeIf { Zones.isoDay(it) == value }?.let { Incoming.OpenDate(it) }
      else -> null
    }
  }
}

/** Reads the intents [MainActivity] gets. They can come from any app, so everything in them is checked. */
object IncomingIntents {
  const val MAX_ICS_BYTES = 1024 * 1024

  /** Null when the intent asks for nothing special (the launcher) or nothing understandable. */
  suspend fun read(context: Context, intent: Intent): Incoming? = when (intent.action) {
    Intent.ACTION_VIEW -> intent.data?.let { if (it.scheme == CalendarLinks.SCHEME) CalendarLinks.parse(it) else ics(context, it) }
    Intent.ACTION_SEND -> {
      @Suppress("DEPRECATION") // the typed getter needs Android 13
      val file = runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
      if (file == null) Incoming.Problem("There is no calendar file in what was shared") else ics(context, file)
    }
    else -> null
  }

  private suspend fun ics(context: Context, uri: Uri): Incoming = withContext(Dispatchers.IO) {
    // Only what the other app hands over itself: a file:// path or one of our own could make us read our private files.
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfterLast('@').startsWith(context.packageName)) {
      return@withContext Incoming.Problem("This file can't be opened from here")
    }
    val bytes = try {
      context.contentResolver.openInputStream(uri)?.use(::upToLimit)
    } catch (_: Exception) { // whatever the other app's provider throws
      null
    }
    when {
      bytes == null -> Incoming.Problem("The file could not be read")
      bytes.size > MAX_ICS_BYTES -> Incoming.Problem("The file is too big (at most 1 MB)")
      else -> String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").let {
        if (it.trimStart().startsWith("BEGIN:VCALENDAR", ignoreCase = true)) Incoming.ImportIcs(it) else Incoming.Problem("This is not a calendar file")
      }
    }
  }

  /** At most one byte more than allowed, which is enough to know. */
  private fun upToLimit(input: InputStream): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() <= MAX_ICS_BYTES) {
      val n = input.read(buffer, 0, minOf(buffer.size, MAX_ICS_BYTES + 1 - out.size()))
      if (n < 1) break
      out.write(buffer, 0, n)
    }
    return out.toByteArray()
  }
}

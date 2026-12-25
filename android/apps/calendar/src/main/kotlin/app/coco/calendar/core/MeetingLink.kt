package app.coco.calendar.core

import java.net.URI

/** Where to join an event online: an http(s) address, or null. */
object MeetingLink {
  private val URL = Regex("""https?://[^\s<>"'\\]+""", RegexOption.IGNORE_CASE)
  private val HOSTS = listOf(
    "meet.google.com", "zoom.us", "zoom.com", "teams.microsoft.com", "teams.live.com", "webex.com", "whereby.com", "meet.jit.si",
    "gotomeeting.com", "goto.com", "chime.aws", "skype.com", "skyroom.online", "bluejeans.com",
  )

  /** A known meeting service's link in the event, else the place when that is a link itself. An ordinary web page in the notes is none. */
  fun of(event: Event): String? {
    val known = listOf(event.url, event.location, event.notes).firstNotNullOfOrNull { text -> urls(text).firstOrNull(::isMeeting) }
    return known ?: event.location.trim().takeIf { URL.matches(it) }
  }

  private fun urls(text: String) = URL.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', ']') }

  private fun isMeeting(url: String): Boolean {
    val host = runCatching { URI(url).host }.getOrNull()?.lowercase() ?: return false
    return HOSTS.any { host == it || host.endsWith(".$it") }
  }
}

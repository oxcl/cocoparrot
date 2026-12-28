package app.coco.messenger.data

import kotlinx.serialization.Serializable

/** A picture or another file of an MMS: in this phone's MMS database ([uri]), or with the server ([id]). */
@Serializable
data class Attachment(val type: String, val uri: String? = null, val id: String? = null, val name: String? = null, val state: String = STORED) {
  val kind: AttachmentKind
    get() = when {
      type.startsWith("image/") -> AttachmentKind.Picture
      type.startsWith("video/") -> AttachmentKind.Video
      type.startsWith("audio/") || type == "application/ogg" -> AttachmentKind.Audio
      type.endsWith("vcard") -> AttachmentKind.Contact
      else -> AttachmentKind.File
    }

  companion object {
    const val STORED = "stored"
    /** Its phone hasn't brought it to the server yet. The third state is "gone": only that phone has it. */
    const val WAITING = "waiting"
  }
}

/** What an MMS says where only text fits: a list, a notification, a search. */
fun mmsSummary(attachments: List<Attachment>, text: String): String {
  val what = attachments.groupingBy { it.kind }.eachCount().map { (kind, n) -> if (n == 1) kind.one else "$n ${kind.many}" }.joinToString(", ")
  return listOf(what, text).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "Empty message" }
}

enum class AttachmentKind(val one: String, val many: String) {
  Picture("Picture", "pictures"),
  Video("Video", "videos"),
  Audio("Audio", "audio files"),
  Contact("Contact", "contacts"),
  File("File", "files"),
}

/** Why an MMS isn't here yet: the network first only says that there is one. */
@Serializable
enum class Fetch(val text: String) {
  Running("Downloading the message…"),
  Waiting("A picture or group message that isn't downloaded yet"),
  Expired("A picture or group message that expired before it was downloaded"),
}

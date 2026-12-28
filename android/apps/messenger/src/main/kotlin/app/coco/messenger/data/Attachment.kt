package app.coco.messenger.data

import kotlinx.serialization.Serializable

/** A picture or another file of an MMS, in this phone's MMS database. */
@Serializable
data class Attachment(val uri: String, val type: String) {
  val kind: AttachmentKind
    get() = when {
      type.startsWith("image/") -> AttachmentKind.Picture
      type.startsWith("video/") -> AttachmentKind.Video
      type.startsWith("audio/") || type == "application/ogg" -> AttachmentKind.Audio
      type.endsWith("vcard") -> AttachmentKind.Contact
      else -> AttachmentKind.File
    }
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

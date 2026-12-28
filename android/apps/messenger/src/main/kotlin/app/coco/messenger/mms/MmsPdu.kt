package app.coco.messenger.mms

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** The network says that an MMS waits at [location]. */
data class MmsNotice(val location: String, val transaction: String, val from: String?, val expiresAt: Long?, val size: Long?)

/** An MMS as it was downloaded. [from] is null when the sender hides it. */
class MmsContent(val from: String?, val to: List<String>, val subject: String?, val parts: List<MmsPart>)

/** [text] is set for plain text and SMIL (the layout), for which Android keeps no file; everything else is [data]. */
class MmsPart(val type: String, val name: String?, val data: ByteArray, val text: String?)

class MmsFormatException(message: String) : Exception(message)

/**
 * The binary form of MMS messages (OMA MMS Encapsulation on top of WAP-230 WSP): what Android hands to the SMS app as it came
 * from the network, so every length is checked and anything odd ends in an [MmsFormatException].
 */
object MmsPdu {
  private const val SEND = 0x80
  private const val SENT = 0x81
  private const val ACCEPTED = 0x80
  private const val NOTIFICATION = 0x82
  private const val RETRIEVED = 0x84

  /** Null for anything but the notice of a new message, e.g. a delivery report. */
  fun notice(pdu: ByteArray, now: Long): MmsNotice? = reading(pdu) { r ->
    val h = r.headers()
    if (h.type != NOTIFICATION) return@reading null
    val location = h.location ?: throw MmsFormatException("No location")
    MmsNotice(location, h.transaction.orEmpty(), h.from, h.expiry?.let { (relative, seconds) -> if (relative) now + seconds * 1000 else seconds * 1000 }, h.size)
  }

  fun content(pdu: ByteArray): MmsContent = reading(pdu) { r ->
    val h = r.headers()
    if (h.type != RETRIEVED) throw MmsFormatException("Not a message: ${h.type}")
    if (h.retrieveStatus != null && h.retrieveStatus != 0x80) throw MmsFormatException("The network answered ${h.retrieveStatus}")
    val type = h.content ?: throw MmsFormatException("No content")
    val parts = ArrayList<MmsPart>()
    r.body(type, r.end, parts, depth = 0)
    MmsContent(h.from, h.to.distinct(), h.subject?.trim()?.ifEmpty { null }, parts)
  }

  /** The answer to a notice: "downloaded", so that the network doesn't announce it again. */
  fun received(transaction: String): ByteArray = ByteArrayOutputStream().apply {
    write(byteArrayOf(0x8C.toByte(), 0x83.toByte(), 0x98.toByte()))
    write(transaction.toByteArray(Charsets.ISO_8859_1))
    // End of text; version 1.2; status: retrieved; delivery reports: no.
    write(byteArrayOf(0, 0x8D.toByte(), 0x92.toByte(), 0x95.toByte(), 0x81.toByte(), 0x91.toByte(), 0x81.toByte()))
  }.toByteArray()

  /**
   * A message to send, from "me": the network fills in the number. The [parts] go in their order, a SMIL first; each needs
   * a name, by which the SMIL means it.
   */
  fun request(transaction: String, to: List<String>, parts: List<MmsPart>): ByteArray = ByteArrayOutputStream().apply {
    bytes(0x8C, SEND)
    bytes(0x98); text(transaction)
    bytes(0x8D, 0x92) // version 1.2
    bytes(0x89, 1, 0x81)
    to.forEach { bytes(0x97); text(if ('@' in it) it else "$it/TYPE=PLMN") }
    bytes(0x86, 0x81, 0x90, 0x81) // no delivery or read reports
    bytes(0x84)
    // multipart/related, which starts with the SMIL
    sized { bytes(0xB3, 0x89); text("application/smil"); bytes(0x8A); text("<${parts.first().name}>") }
    uintvar(parts.size)
    for (p in parts) {
      val data = p.text?.toByteArray() ?: p.data
      val headers = ByteArrayOutputStream().apply {
        sized {
          if (p.type == "text/plain") bytes(0x83) else text(p.type)
          if (p.text != null) bytes(0x81, 0xEA) // UTF-8
          bytes(0x85); text(p.name!!)
        }
        bytes(0xC0); text("\"<${p.name}>")
        bytes(0x8E); text(p.name!!)
      }
      uintvar(headers.size())
      uintvar(data.size)
      headers.writeTo(this)
      write(data)
    }
  }.toByteArray()

  /** Why the network didn't take what was sent, from its answer [pdu]; null if it did, or answered nothing we know. */
  fun refusal(pdu: ByteArray): String? = try {
    reading(pdu) { it.headers() }.takeIf { it.type == SENT && (it.responseStatus ?: ACCEPTED) != ACCEPTED }
      ?.let { h -> h.responseText?.trim()?.ifEmpty { null } ?: "code ${h.responseStatus}" }
  } catch (e: MmsFormatException) {
    null
  }

  private fun ByteArrayOutputStream.bytes(vararg b: Int) = b.forEach(::write)

  private fun ByteArrayOutputStream.text(s: String) {
    val b = s.toByteArray()
    if (b.isNotEmpty() && b[0] < 0) write(0x7F) // so that it isn't taken for a number
    write(b)
    write(0)
  }

  /** With its length in front. */
  private fun ByteArrayOutputStream.sized(block: ByteArrayOutputStream.() -> Unit) {
    val value = ByteArrayOutputStream().apply(block)
    if (value.size() < 31) write(value.size()) else { write(31); uintvar(value.size()) }
    value.writeTo(this)
  }

  private fun ByteArrayOutputStream.uintvar(n: Int) {
    var shift = 28
    while (shift > 0 && n shr shift == 0) shift -= 7
    while (shift > 0) {
      write(0x80 or ((n shr shift) and 0x7F))
      shift -= 7
    }
    write(n and 0x7F)
  }

  private fun <T> reading(pdu: ByteArray, block: (Reader) -> T): T = try {
    block(Reader(pdu, 0, pdu.size))
  } catch (e: IndexOutOfBoundsException) {
    throw MmsFormatException("Cut off")
  }
}

private class Headers {
  var type = 0
  var transaction: String? = null
  var location: String? = null
  var from: String? = null
  val to = ArrayList<String>()
  var subject: String? = null
  /** Relative or not, in seconds. */
  var expiry: Pair<Boolean, Long>? = null
  var size: Long? = null
  var retrieveStatus: Int? = null
  var responseStatus: Int? = null
  var responseText: String? = null
  var content: ContentType? = null
}

private class ContentType(val type: String, val name: String?, val charset: Int?)

private class Reader(private val b: ByteArray, private var at: Int, val end: Int) {
  private val more get() = at < end
  private fun peek() = if (more) b[at].toInt() and 0xFF else throw MmsFormatException("Cut off")
  private fun byte() = peek().also { at++ }

  fun headers(): Headers {
    val h = Headers()
    while (more && h.content == null) {
      if (peek() < 0x80) { // a header by name, of some network's own
        text()
        skipValue()
        continue
      }
      when (byte()) {
        0x8C -> h.type = byte()
        0x98 -> h.transaction = text()
        0x83 -> h.location = text()
        0x97, 0x82 -> address(encoded())?.let { h.to += it }
        0x96 -> h.subject = encoded()
        0x89 -> value().let { v -> if (v.byte() == 0x80) h.from = address(v.encoded()) }
        0x88 -> value().let { v -> h.expiry = (v.byte() == 0x81) to v.long() }
        0x8E -> h.size = long()
        0x99 -> h.retrieveStatus = byte()
        0x92 -> h.responseStatus = byte()
        0x93 -> h.responseText = encoded()
        0x84 -> h.content = contentType() // the last one: the message itself follows
        else -> skipValue()
      }
    }
    return h
  }

  /** What follows [type], up to [until]. */
  fun body(type: ContentType, until: Int, into: MutableList<MmsPart>, depth: Int) {
    if (!type.type.startsWith("application/vnd.wap.multipart.") && !type.type.startsWith("multipart/")) {
      add(type, null, b.copyOfRange(at, until), into)
      return
    }
    if (depth > 3) throw MmsFormatException("Too deep")
    val count = uintvar()
    var i = 0L
    while (i++ < count && at < until) {
      val headers = uintvar()
      val size = uintvar()
      val start = at + headers
      val stop = start + size
      if (stop > until) throw MmsFormatException("A part is longer than the message")
      val r = Reader(b, at, start.toInt())
      val partType = r.contentType()
      val (name, encoding) = r.partHeaders()
      val part = Reader(b, start.toInt(), stop.toInt())
      if (partType.type.startsWith("application/vnd.wap.multipart.") || partType.type.startsWith("multipart/")) part.body(partType, stop.toInt(), into, depth + 1)
      else add(partType, name, decoded(b.copyOfRange(start.toInt(), stop.toInt()), encoding), into)
      at = stop.toInt()
    }
  }

  private fun add(type: ContentType, name: String?, data: ByteArray, into: MutableList<MmsPart>) {
    val text = if (type.type == "text/plain" || type.type == "application/smil") String(data, charset(type.charset)) else null
    into += MmsPart(type.type, type.name ?: name, data, text)
  }

  /** Its name (Content-Location), and how its data is written, if in text. */
  private fun partHeaders(): Pair<String?, String?> {
    var name: String? = null
    var encoding: String? = null
    while (more) {
      if (peek() < 0x80) {
        val field = text()
        if (field.equals("Content-Transfer-Encoding", ignoreCase = true) && more && peek() in 0x20..0x7F) encoding = text().lowercase() else skipValue()
      } else if (byte() == 0x8E) name = text()
      else skipValue()
    }
    return name to encoding
  }

  fun contentType(): ContentType {
    if (peek() > 31) return ContentType(mediaType(), null, null)
    val v = value()
    val type = v.mediaType()
    var name: String? = null
    var charset: Int? = null
    while (v.more) {
      if (v.peek() < 0x80) { // a parameter by name
        val key = v.text()
        val said = if (v.more && v.peek() in 0x20..0x7F) v.text() else null.also { if (v.more) v.skipValue() }
        if (key.equals("name", ignoreCase = true)) name = said
        continue
      }
      when (v.byte()) {
        0x81 -> charset = v.number()
        0x85, 0x86, 0x97, 0x98 -> name = v.text()
        else -> v.skipValue()
      }
    }
    return ContentType(type, name, charset)
  }

  private fun mediaType(): String =
    if (peek() >= 0x80) TYPES[byte() and 0x7F] ?: "application/octet-stream" else text().substringBefore(';').trim().lowercase()

  /** A value with its length in front, as a reader of its own. */
  private fun value(): Reader {
    val n = byte().let { if (it == 31) uintvar() else if (it < 31) it.toLong() else throw MmsFormatException("Expected a length") }
    if (n > end - at) throw MmsFormatException("Longer than the message")
    return Reader(b, at, at + n.toInt()).also { at += n.toInt() }
  }

  /** WSP says of every value how long it is, also of one we don't know. */
  private fun skipValue() {
    when (peek()) {
      in 0..31 -> value()
      in 32..127 -> text()
      else -> at++
    }
  }

  private fun bytesOfText(): ByteArray {
    // A quote stands before text that starts with a high byte, or around quoted text (which ends without one).
    if (more && (peek() == 0x7F || peek() == 0x22)) at++
    val start = at
    while (byte() != 0) Unit
    return b.copyOfRange(start, at - 1)
  }

  private fun text() = String(bytesOfText(), Charsets.UTF_8)

  /** Text that may say which characters it is in. */
  private fun encoded(): String {
    if (!more || peek() > 31) return text()
    val v = value()
    val charset = charset(v.number())
    return if (charset == Charsets.UTF_16) String(b, v.at, v.end - v.at, charset).trimEnd('\u0000') else String(v.bytesOfText(), charset)
  }

  private fun number(): Int = if (peek() >= 0x80) byte() and 0x7F else long().toInt()

  private fun long(): Long {
    val n = byte()
    if (n !in 1..8) throw MmsFormatException("Not a number")
    var v = 0L
    repeat(n) { v = (v shl 8) or byte().toLong() }
    return v
  }

  private fun uintvar(): Long {
    var v = 0L
    repeat(5) {
      val next = byte()
      v = (v shl 7) or (next and 0x7F).toLong()
      if (next < 0x80) return v
    }
    throw MmsFormatException("Not a number")
  }

  /** "+15551234567/TYPE=PLMN" is a number, "a@b.c" a mail address. */
  private fun address(text: String): String? = text.substringBefore("/TYPE=").trim().ifEmpty { null }

  /** By its number in the IANA list (MIBenum). */
  private fun charset(id: Int?): Charset = when (id) {
    4 -> Charsets.ISO_8859_1
    1000, 1015 -> Charsets.UTF_16
    1013 -> Charsets.UTF_16BE
    1014 -> Charsets.UTF_16LE
    17 -> named("Shift_JIS")
    2026 -> named("Big5")
    2025 -> named("GB2312")
    113 -> named("GBK")
    2251 -> named("windows-1251")
    2252 -> named("windows-1252")
    else -> Charsets.UTF_8 // and ASCII, which is part of it
  }

  private fun named(name: String) = runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)

  private fun decoded(data: ByteArray, encoding: String?): ByteArray = when (encoding) {
    "base64" -> try {
      java.util.Base64.getMimeDecoder().decode(data)
    } catch (e: IllegalArgumentException) {
      data
    }
    "quoted-printable" -> quotedPrintable(data)
    else -> data
  }

  private fun quotedPrintable(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(data.size)
    var i = 0
    while (i < data.size) {
      if (data[i] != '='.code.toByte()) {
        out.write(data[i++].toInt())
        continue
      }
      val code = if (i + 2 < data.size) String(data, i + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16) else null
      if (code != null) out.write(code)
      else if (i + 1 < data.size && data[i + 1] == '\n'.code.toByte()) i-- // a line that goes on, with a short line end
      i += 3
    }
    return out.toByteArray()
  }

  private companion object {
    /** The types that have a number (WAP-230, table 40). */
    val TYPES = mapOf(
      0x02 to "text/html", 0x03 to "text/plain", 0x06 to "text/x-vcalendar", 0x07 to "text/x-vcard",
      0x0B to "multipart/*", 0x0C to "multipart/mixed", 0x0F to "multipart/alternative",
      0x1D to "image/gif", 0x1E to "image/jpeg", 0x1F to "image/tiff", 0x20 to "image/png", 0x21 to "image/vnd.wap.wbmp",
      0x22 to "application/vnd.wap.multipart.*", 0x23 to "application/vnd.wap.multipart.mixed",
      0x26 to "application/vnd.wap.multipart.alternative", 0x33 to "application/vnd.wap.multipart.related",
    )
  }
}

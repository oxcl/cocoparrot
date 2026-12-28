package app.coco.messenger.mms

import app.coco.messenger.data.Attachment
import app.coco.messenger.data.mmsSummary
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class MmsPduTest {
  private fun bytes(vararg parts: Any): ByteArray = ByteArrayOutputStream().apply {
    parts.forEach {
      when (it) {
        is Int -> write(it)
        is String -> { write(it.toByteArray()); write(0) }
        is ByteArray -> write(it)
      }
    }
  }.toByteArray()

  private fun sized(b: ByteArray) = if (b.size < 31) bytes(b.size, b) else bytes(31, uintvar(b.size), b)
  private fun uintvar(n: Int) = if (n < 128) bytes(n) else bytes(0x80 or (n shr 7), n and 0x7F)
  private fun from(a: String) = bytes(0x89, sized(bytes(0x80, a)))
  private fun part(headers: ByteArray, data: ByteArray) = bytes(uintvar(headers.size), uintvar(data.size), headers, data)

  private val notice = bytes(
    0x8C, 0x82, 0x98, "T1", 0x8D, 0x92, from("+15551234567/TYPE=PLMN"), 0x8A, 0x80, 0x8E, 2, 0x10, 0x00,
    0x88, sized(bytes(0x81, 2, 0x0E, 0x10)), 0x83, "http://mms.example/x?1",
  )
  private val jpeg = ByteArray(300) { it.toByte() }

  private fun message(vararg parts: ByteArray) = bytes(
    0x8C, 0x84, 0x98, "T1", 0x8D, 0x92, 0x85, 4, 1, 2, 3, 4, from("+15551234567/TYPE=PLMN"),
    0x97, "+15550000001/TYPE=PLMN", 0x82, sized(bytes(0xEA, "+15550000002/TYPE=PLMN")), 0x96, sized(bytes(0xEA, "Բարև")),
    "X-Carrier-Own", "whatever", 0x84, sized(bytes(0xB3, 0x89, "application/smil", 0x8A, "<smil>")), uintvar(parts.size), bytes(*parts),
  )

  private val smil = part(bytes("application/smil"), "<smil/>".toByteArray())
  private val text = part(sized(bytes(0x83, 0x81, 0xEA)), "Привет".toByteArray())
  private val picture = part(bytes(sized(bytes(0x9E, 0x85, "a.jpg")), 0x8E, "a.jpg", 0xC0, "\"<a>"), jpeg)

  /** What we send, read as the one it goes to gets it. */
  @Test fun writesAMessage() {
    val picture = MmsPart("image/jpeg", "picture0.jpg", jpeg, null)
    val words = MmsPart("text/plain", "text.txt", ByteArray(0), "Բարև 🌞")
    val sent = MmsPdu.request("T9", listOf("+15551234567"), listOf(MmsSender.smil(listOf(picture, words)), picture, words))
    assertEquals(listOf(0x8C, 0x80, 0x98), sent.take(3).map { it.toInt() and 0xFF })
    val m = MmsPdu.content(sent.clone().also { it[1] = 0x84.toByte() })
    assertNull("the network says who it is from", m.from)
    assertEquals(listOf("+15551234567"), m.to)
    assertEquals(listOf("application/smil", "image/jpeg", "text/plain"), m.parts.map { it.type })
    assertEquals(listOf("smil.xml", "picture0.jpg", "text.txt"), m.parts.map { it.name })
    assertArrayEquals(jpeg, m.parts[1].data)
    assertEquals("Բարև 🌞", m.parts[2].text)
  }

  @Test fun writesTextToAGroup() {
    val words = MmsPart("text/plain", "text.txt", ByteArray(0), "Hi all")
    val page = MmsSender.smil(listOf(words))
    assertTrue("a page although there is no picture", page.text!!.contains("<par dur=\"5000ms\"><text src=\"text.txt\""))
    val m = MmsPdu.content(MmsPdu.request("T9", listOf("+15551234567", "+15557654321", "a@b.example"), listOf(page, words)).also { it[1] = 0x84.toByte() })
    assertEquals(listOf("+15551234567", "+15557654321", "a@b.example"), m.to)
    assertEquals("Hi all", m.parts[1].text)
  }

  @Test fun writesALargeOne() {
    val large = ByteArray(300_000) { (it * 7).toByte() }
    val sent = MmsPdu.request("T9", listOf("1"), listOf(MmsPart("image/jpeg", "a.jpg", large, null)))
    assertArrayEquals(large, MmsPdu.content(sent.also { it[1] = 0x84.toByte() }).parts.single().data)
  }

  @Test fun readsHowSendingWent() {
    assertNull(MmsPdu.refusal(bytes(0x8C, 0x81, 0x98, "T9", 0x8D, 0x92, 0x92, 0x80, 0x8B, "id-1")))
    assertEquals("No credit", MmsPdu.refusal(bytes(0x8C, 0x81, 0x98, "T9", 0x8D, 0x92, 0x92, 0x82, 0x93, "No credit")))
    assertEquals("code 130", MmsPdu.refusal(bytes(0x8C, 0x81, 0x98, "T9", 0x8D, 0x92, 0x92, 0x82)))
    assertNull("nothing we know", MmsPdu.refusal(bytes()))
  }

  @Test fun readsTheNotice() {
    val n = MmsPdu.notice(notice, now = 1000)!!
    assertEquals(MmsNotice("http://mms.example/x?1", "T1", "+15551234567", 1000 + 3600_000L, 4096), n)
    assertNull("a delivery report", MmsPdu.notice(bytes(0x8C, 0x86, 0x8D, 0x92), 0))
  }

  @Test fun readsAMessageWithTextAndAPicture() {
    val m = MmsPdu.content(message(smil, text, picture))
    assertEquals("+15551234567", m.from)
    assertEquals(listOf("+15550000001", "+15550000002"), m.to)
    assertEquals("Բարև", m.subject)
    assertEquals(listOf("application/smil", "text/plain", "image/jpeg"), m.parts.map { it.type })
    assertEquals("Привет", m.parts[1].text)
    assertEquals("a.jpg", m.parts[2].name)
    assertArrayEquals(jpeg, m.parts[2].data)
  }

  @Test fun readsPartsWrittenAsText() {
    val base64 = part(bytes("image/png", "Content-Transfer-Encoding", "base64"), java.util.Base64.getEncoder().encode(jpeg))
    val quoted = part(bytes(0x83, "Content-Transfer-Encoding", "quoted-printable"), "a=3Db=\r\nc".toByteArray())
    val m = MmsPdu.content(message(base64, quoted))
    assertArrayEquals(jpeg, m.parts[0].data)
    assertEquals("a=bc", m.parts[1].text)
  }

  @Test fun readsPartsInParts_andUtf16() {
    val inner = part(bytes(0xA6), bytes(1, part(sized(bytes(0x83, 0x81, 2, 0x03, 0xF7)), "Hi ё".toByteArray(Charsets.UTF_16))))
    assertEquals("Hi ё", MmsPdu.content(message(inner)).parts.single().text)
  }

  @Test fun refusesWhatIsCutOffOrLies() {
    val whole = message(smil, text, picture)
    for (n in 0 until whole.size) {
      try {
        MmsPdu.content(whole.copyOf(n))
      } catch (e: MmsFormatException) {
        continue // the only way it may fail
      }
    }
    for (n in 0 until notice.size) runCatching { MmsPdu.notice(notice.copyOf(n), 0) }.exceptionOrNull()?.let { assertEquals(MmsFormatException::class, it::class) }
    val random = java.util.Random(1)
    repeat(20_000) {
      val broken = whole.clone().also { b -> repeat(3) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() } }
      runCatching { MmsPdu.content(broken) }.exceptionOrNull()?.let { assertEquals("$it", MmsFormatException::class, it::class) }
    }
    assertThrows(MmsFormatException::class.java) { MmsPdu.content(notice) }
    assertThrows(MmsFormatException::class.java) { MmsPdu.content(bytes(0x8C, 0x84, 0x99, 0xE2, 0x84, 0x83, "Expired")) }
  }

  @Test fun confirms() = assertArrayEquals(bytes(0x8C, 0x83, 0x98, "T1", 0x8D, 0x92, 0x95, 0x81, 0x91, 0x81), MmsPdu.received("T1"))

  @Test fun aMessageIsWithOnePersonOrAGroup() {
    val own = setOf("5550000001")
    assertEquals(MmsPeople("+15551234567", null), mmsPeople("+15551234567", listOf("+15550000009"), own)) // the SIM says another number
    assertEquals(MmsPeople("+15551234567", null), mmsPeople("+15551234567", emptyList(), own))
    assertEquals(MmsPeople("+15550000002, +15551234567", "+15551234567"), mmsPeople("+15551234567", listOf("5550000001", "+15550000002"), own))
    assertEquals(MmsPeople("+15550000002, +15551234567", null), mmsPeople(null, listOf("+15551234567", "+15550000002"), own)) // one's own
    assertEquals(MmsPeople("Unknown sender", null), mmsPeople(null, emptyList(), own))
  }

  @Test fun saysInWordsWhatIsInIt() {
    val picture = Attachment("image/jpeg", "content://mms/part/1")
    assertEquals("Picture\nLook", mmsSummary(listOf(picture), "Look"))
    assertEquals("2 pictures, Video", mmsSummary(listOf(picture, picture, Attachment("video/mp4")), ""))
    assertEquals("Hi all", mmsSummary(emptyList(), "Hi all"))
  }
}

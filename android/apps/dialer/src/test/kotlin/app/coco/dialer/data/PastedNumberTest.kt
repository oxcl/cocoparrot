package app.coco.dialer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PastedNumberTest {
  @Test fun aNumberIsReadHoweverItIsWritten() {
    mapOf(
      "077 123 456" to "077123456",
      "+374 (77) 12-34-56" to "+37477123456",
      "(077) 123.456\n" to "077123456",
      "\u202a+374 77\u00a0123\u2011456\u202c" to "+37477123456",
      "tel:+37477123456" to "+37477123456",
      "Room 5, call Anna: 077 123456, after 6" to "077123456",
      "077123456, 099654321" to "077123456",
      "٠٧٧١٢٣٤٥٦" to "077123456",
      "*100#" to "*100#",
      "0800123,,4#" to "0800123,,4#",
      "112" to "112",
    ).forEach { (copied, number) -> assertEquals(copied, number, numberIn(copied)) }
  }

  @Test fun textWithoutANumber_hasNone() = listOf("", "Anna Bakery", "+", "#*").forEach { assertNull(it, numberIn(it)) }
}

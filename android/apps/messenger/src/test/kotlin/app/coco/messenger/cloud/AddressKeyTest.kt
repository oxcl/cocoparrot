package app.coco.messenger.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Must match workers/messenger/src/lib.ts addressKey so pins line up with the cloud. */
class AddressKeyTest {
  @Test fun formattedAndPlainNumbersMatch() {
    assertEquals("5551234567", addressKey("+1 (555) 123-4567"))
    assertEquals("5551234567", addressKey("5551234567"))
    assertEquals("9123456789", addressKey("+98 912 345 6789"))
    assertEquals("9123456789", addressKey("09123456789"))
  }

  @Test fun onlyNumbersGetReplies() {
    for (number in listOf("+37433280315", "(555) 123-4567", "12345")) assertTrue(number, canReceive(number))
    for (name in listOf("Team", "MaiThai", "4Life", "")) assertFalse(name, canReceive(name))
  }

  @Test fun shortCodesAndNamesAreKept() {
    assertEquals("12345", addressKey("12345"))
    assertEquals("google", addressKey("Google"))
  }

  @Test fun aGroupIsTheSameHoweverItIsWritten() {
    assertEquals("5551230001,5551230002", addressKey("+1 (555) 123-0002, +15551230001"))
    assertEquals(addressKey("5551230001,5551230002"), addressKey("5551230001,5551230002,+15551230001"))
    assertEquals("5551230001,a@bexample", addressKey("a@b.example, 5551230001"))
    assertEquals("smith,co", addressKey("Smith, Co")) // a sender name
    assertFalse(canReceive("5551230001,5551230002"))
  }
}

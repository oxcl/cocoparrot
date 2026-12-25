package app.coco.messenger.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

/** Must match workers/messenger/src/lib.ts addressKey so pins line up with the cloud. */
class AddressKeyTest {
  @Test fun formattedAndPlainNumbersMatch() {
    assertEquals("5551234567", addressKey("+1 (555) 123-4567"))
    assertEquals("5551234567", addressKey("5551234567"))
    assertEquals("9123456789", addressKey("+98 912 345 6789"))
    assertEquals("9123456789", addressKey("09123456789"))
  }

  @Test fun shortCodesAndNamesAreKept() {
    assertEquals("12345", addressKey("12345"))
    assertEquals("google", addressKey("Google"))
  }
}

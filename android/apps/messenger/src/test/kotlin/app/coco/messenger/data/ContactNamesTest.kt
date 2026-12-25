package app.coco.messenger.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactNamesTest {
  private val names = ContactNames(listOf("Ani" to "055 501234", "Mom" to "+98 912 555 0199", "Bank" to "8080", "Work" to "+1 (555) 010-4477", "Team" to "Team"))

  @Test fun aNumberIsFoundHoweverItIsWritten() {
    for (n in listOf("+37455501234", "0037455501234", "055501234", "55-50-12-34")) assertEquals(n, "Ani", names.of(n))
    for (n in listOf("09125550199", "+989125550199")) assertEquals(n, "Mom", names.of(n))
    assertEquals("Work", names.of("5550104477"))
  }

  @Test fun shortNumbersMatchOnlyExactly() {
    assertEquals("Bank", names.of("8080"))
    for (n in listOf("98080", "080", "+37455508080")) assertNull(n, names.of(n))
  }

  @Test fun anotherNumberOrASenderNameHasNoName() {
    for (n in listOf("+37455501235", "Team", "Ani", "", "0")) assertNull(n, names.of(n))
  }
}

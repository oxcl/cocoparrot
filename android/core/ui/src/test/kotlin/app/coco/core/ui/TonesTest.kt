package app.coco.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TonesTest {
  @Test fun initials_ofTheFirstAndLastWord() {
    assertEquals("DP", initials("Daniel Park"))
    assertEquals("MG", initials("maria del Carmen garcia"))
    assertEquals("G", initials("Google"))
    assertEquals("EL", initials("emma.lee@example.com"))
    assertEquals("BM", initials("BANK-MELLI"))
    assertEquals("ԱՄ", initials("Անի Մարտիրոսյան"))
  }

  @Test fun initials_ofArabicScript_areOneLetter_soTheyDontJoin() = assertEquals("ع", initials("علی رضایی"))

  @Test fun initials_ofANumber_areNone() {
    assertNull(initials("+1 555 201 3344"))
    assertNull(initials("30001234"))
    assertNull(initials(""))
  }

  @Test fun aNameKeepsItsColour() = assertEquals(Tones.of("Line 1"), Tones.of(" line 1 "))

  @Test fun labelTextIsReadable() = (Tones.all + Tones.Neutral).forEach {
    assertTrue("$it", contrast(it.text, it.fill) >= 4.5f)
    assertTrue("$it", contrast(it.textDark, it.fillDark) >= 4.5f)
  }
}

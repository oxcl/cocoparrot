package app.coco.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallationIdTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun file() = java.io.File(tmp.root, "nobackup/installation_id")

  @Test fun usesAndroidId_whenThePhoneHasOne() {
    val id = InstallationId({ "3f2a9c01b7d45e68" }, file())
    assertEquals("3f2a9c01b7d45e68", id.get())
    assertFalse("nothing stored when ANDROID_ID works", file().exists())
  }

  @Test fun missingOrShortAndroidId_fallsBackToOneRandomIdThatIsKept() {
    val first = InstallationId({ null }, file()).get()
    assertTrue(first, Regex("[0-9a-f]{32}").matches(first))
    assertEquals(first, InstallationId({ "abc" }, file()).get())
    assertEquals(first, file().readText())
  }

  @Test fun aCorruptStoredId_isReplaced() {
    file().parentFile!!.mkdirs()
    file().writeText("not valid!")
    val id = InstallationId({ "" }, file()).get()
    assertNotEquals("not valid!", id)
    assertTrue(InstallationId.isValid(id))
  }

  @Test fun isValid_matchesWhatTheServerAccepts() {
    assertTrue(InstallationId.isValid("0123456789abcdef"))
    assertTrue(InstallationId.isValid("A_b-" + "x".repeat(124)))
    assertFalse(InstallationId.isValid("0123456789abcde"))
    assertFalse(InstallationId.isValid("x".repeat(129)))
    assertFalse(InstallationId.isValid("0123456789abcdef!"))
    assertFalse(InstallationId.isValid("0123456789 abcdef"))
  }
}

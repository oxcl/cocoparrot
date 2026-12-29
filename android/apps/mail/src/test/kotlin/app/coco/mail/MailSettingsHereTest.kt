package app.coco.mail

import app.coco.core.ai.Rule
import app.coco.core.ai.SendChoice
import app.coco.core.ai.TranslationPrefs
import app.coco.core.calendar.Calendar
import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MailSettingsHereTest {
  private val settings = MailSettings(MemoryKeyValueStore())
  private val translation = TranslationPrefs(MemoryKeyValueStore())
  private val here = MailSettingsHere(settings, translation)
  private val usualTranslation = translation.settings.value

  @Test fun everythingGoesToAnotherPhoneAndBackToTheUsual() {
    val usual = settings.calendar.value
    assertTrue(here.read().isEmpty())
    settings.setCalendar(Calendar.entries.first { it != usual })
    translation.setOffer(false); translation.setTarget(if (usualTranslation.target == "fr") "de" else "fr"); translation.setLanguage("hy", Rule.Always)
    translation.setContact("mail:ann@x.test", Rule.Never); translation.setSending("mail:ann@x.test", SendChoice(null))
    val all = here.read()
    val translated = translation.settings.value
    assertEquals(6, all.size)

    all.keys.forEach { here.write(it, null) }
    assertEquals(usual, settings.calendar.value)
    assertEquals(usualTranslation, translation.settings.value)

    all.forEach(here::write)
    assertEquals(all, here.read())
    assertEquals(translated, translation.settings.value)
  }

  @Test fun whatNobodyKnowsChangesNothing() {
    for ((name, value) in listOf("calendar" to "mayan", "translation/contact/mail:a@x.test" to "Maybe", "later" to "x")) here.write(name, value)
    assertTrue(here.read().isEmpty())
  }
}

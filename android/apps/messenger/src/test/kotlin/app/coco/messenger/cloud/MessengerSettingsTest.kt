package app.coco.messenger.cloud

import app.coco.core.ai.Rule
import app.coco.core.ai.SendChoice
import app.coco.core.ai.TranslationPrefs
import app.coco.core.ai.TranslationSettings
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.store.JdbcSqlDb
import app.coco.core.ui.Look
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.BubbleShape
import app.coco.messenger.data.ChatLook
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.Prefs
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.SwipeTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessengerSettingsTest {
  private val db = JdbcSqlDb(PhoneState.SCHEMA)
  private val phone = PhoneState(db)
  private val config = CloudConfig(MemoryKeyValueStore())
  private val translation = TranslationPrefs(MemoryKeyValueStore())
  private var look = Look()
  private val settings = MessengerSettings(phone, config, translation) { look = it(look) }
  private val usualTranslation = translation.settings.value

  @After fun done() {
    PrefsStore.change { Prefs() }
    db.close()
  }

  /** All that can be set, written to a phone as it is new; then all of it back to the usual. */
  @Test fun everythingGoesToAnotherPhoneAndBackToTheUsual() {
    PrefsStore.init(MemoryKeyValueStore())
    val own = Prefs(newSim = 3, answerSim = 4) // of this phone alone
    PrefsStore.change { own }
    val prefs = Prefs(1.25f, "dots", BubbleShape.Square, true, SwipeTo.Archive, true, 5, 3, 4, copyButton = false, copyCodes = true, shamsi = true)
    PrefsStore.change { prefs }
    config.spamFilter = false
    phone.setLook("5550100") { ChatLook("green", "picture:x", ChatLook.ALWAYS, sim = 2) }
    phone.setLook("1,2") { ChatLook(sim = 2) }
    phone.block(Blocked("5550101", "+1 555-0101", word = false))
    phone.block(Blocked("casino", "Casino", word = true))
    val target = if (usualTranslation.target == "fr") "de" else "fr"
    translation.setOffer(false); translation.setTarget(target); translation.setLanguage("hy", Rule.Always)
    translation.setContact("sms:5550100", Rule.Never); translation.setSending("sms:5550100", SendChoice("hy")); translation.setSending("sms:1", SendChoice(null))
    val all = settings.read()
    // Every one of Prefs but the two SIM cards, the spam filter, a chat, two blocked, six of translation.
    assertEquals(Prefs::class.java.declaredFields.count { !it.name.startsWith("$") && !java.lang.reflect.Modifier.isStatic(it.modifiers) } - 2 + 1 + 1 + 2 + 6, all.size)

    all.keys.forEach { settings.write(it, null) }
    assertEquals(own, PrefsStore.current.value)
    assertTrue(config.spamFilter)
    assertEquals(setOf(ChatLook(sim = 2)), phone.looks.value.values.toSet())
    assertTrue(phone.blocked.value.isEmpty())
    assertEquals(usualTranslation, translation.settings.value)
    assertTrue(settings.read().isEmpty())

    all.forEach(settings::write)
    assertEquals(all, settings.read())
    assertEquals(prefs, PrefsStore.current.value)
    assertFalse(config.spamFilter)
    assertEquals(ChatLook("green", "picture:x", ChatLook.ALWAYS, sim = 2), phone.looks.value["5550100"])
    assertEquals(setOf("Casino", "+1 555-0101"), phone.blocked.value.map { it.name }.toSet())
    assertEquals(
      TranslationSettings(false, target, mapOf("hy" to Rule.Always), mapOf("sms:5550100" to Rule.Never), mapOf("sms:5550100" to SendChoice("hy"), "sms:1" to SendChoice(null))),
      translation.settings.value,
    )
  }

  @Test fun theLookIsAmongThem_andWhatNobodyKnowsChangesNothing() {
    settings.write("theme", "Dark"); settings.write("black", "true"); settings.write("accent", "green")
    val set = look
    assertEquals("Dark", set.theme.name); assertTrue(set.black); assertEquals("green", set.accent)
    PrefsStore.init(MemoryKeyValueStore())
    for ((name, value) in listOf("theme" to "Sepia", "accent" to "plaid", "swipe" to "Fly", "bubbles" to "Star", "undoSeconds" to "999", "chat/1" to "?", "translation/language/hy" to "Maybe", "later" to "x", "later/x" to "y")) settings.write(name, value)
    assertEquals(set, look)
    assertEquals(Prefs(), PrefsStore.current.value)
    assertEquals(usualTranslation, translation.settings.value)
    assertTrue(phone.looks.value.isEmpty())
    settings.write("theme", null); settings.write("black", null); settings.write("accent", null)
    assertEquals(Look(), look)
  }
}

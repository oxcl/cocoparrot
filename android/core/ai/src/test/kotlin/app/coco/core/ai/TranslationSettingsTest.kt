package app.coco.core.ai

import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationSettingsTest {
  private val s = TranslationSettings(target = "en")

  @Test fun nothingToDoForTheTargetLanguage() {
    assertEquals(Decision.Hidden, s.copy(contacts = mapOf("sms:1" to Rule.Always)).decide("en", "sms:1"))
  }

  @Test fun asksByDefaultAndNotWhenOffersAreOff() {
    assertEquals(Decision.Offer, s.decide("hy", "sms:1"))
    assertEquals(Decision.Hidden, s.copy(offer = false).decide("hy", "sms:1"))
  }

  @Test fun languageRules() {
    assertEquals(Decision.Auto, s.copy(languages = mapOf("hy" to Rule.Always)).decide("hy", null))
    assertEquals(Decision.Hidden, s.copy(languages = mapOf("hy" to Rule.Never)).decide("hy", null))
    assertEquals(Decision.Offer, s.copy(languages = mapOf("hy" to Rule.Never)).decide("fa", null))
    assertEquals(Decision.Auto, s.copy(offer = false, languages = mapOf("hy" to Rule.Always)).decide("hy", null))
  }

  @Test fun aContactRuleBeatsTheLanguageRule() {
    val both = s.copy(languages = mapOf("hy" to Rule.Always), contacts = mapOf("sms:1" to Rule.Never))
    assertEquals(Decision.Hidden, both.decide("hy", "sms:1"))
    assertEquals(Decision.Auto, both.decide("hy", "sms:2"))
    val other = s.copy(languages = mapOf("hy" to Rule.Never), contacts = mapOf("sms:1" to Rule.Always))
    assertEquals(Decision.Auto, other.decide("hy", "sms:1"))
  }

  @Test fun settingsSurviveARestart() {
    val kv = MemoryKeyValueStore()
    val prefs = TranslationPrefs(kv, defaultTarget = "fa")
    assertEquals("fa", prefs.settings.value.target)
    prefs.setTarget("en")
    prefs.setLanguage("hy", Rule.Always)
    prefs.setContact("sms:1", Rule.Never)
    prefs.setOffer(false)
    prefs.setLanguage("ru", Rule.Never)
    prefs.setLanguage("ru", null)
    val again = TranslationPrefs(kv, defaultTarget = "fa").settings.value
    assertEquals(TranslationSettings(offer = false, target = "en", languages = mapOf("hy" to Rule.Always), contacts = mapOf("sms:1" to Rule.Never)), again)
  }
}

class AutoTranslatesTest {
  private val s = TranslationSettings(target = "en", languages = mapOf("hy" to Rule.Always, "ru" to Rule.Never), contacts = mapOf("sms:1" to Rule.Always, "sms:2" to Rule.Never))

  @Test fun onlyAlwaysRulesTranslateWithoutAsking() {
    assertEquals(true, s.autoTranslates("hy", "sms:9")) // language rule
    assertEquals(false, s.autoTranslates("fa", "sms:9")) // no rule: a notification never asks, so it stays as is
    assertEquals(false, s.autoTranslates("ru", "sms:9"))
    assertEquals(false, s.copy(languages = emptyMap()).autoTranslates("hy", null))
  }

  @Test fun contactRulesDecideEvenWhenTheLanguageIsUnknown() {
    assertEquals(true, s.autoTranslates(null, "sms:1"))
    assertEquals(false, s.autoTranslates("hy", "sms:2")) // contact Never beats language Always
    assertEquals(false, s.autoTranslates(null, "sms:9"))
  }

  @Test fun neverForTextAlreadyInTheTargetLanguage() {
    assertEquals(false, s.autoTranslates("en", "sms:1"))
  }
}

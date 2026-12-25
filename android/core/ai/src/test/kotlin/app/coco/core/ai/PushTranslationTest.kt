package app.coco.core.ai

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.common.OneTimeCode
import app.coco.core.items.CocoItem
import app.coco.core.items.text
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushTranslationTest {
  private var calls = 0
  private var failing = false
  private var from = "hy"
  private var answer: (String) -> String = { "<$it>" }
  private val item = CocoItem(app = "sms", id = "1", container = "c", thread = "t", date = 1, title = "Mom", snippet = "Բարև, ինչպես ես? Վաղը կհանդիպենք։")

  private fun client() = TranslateClient(
    CocoHttp.client(
      baseUrl = { "https://example.test/" },
      engine = MockEngine { req ->
        calls++
        if (failing) return@MockEngine respond("{}", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "application/json"))
        val body = CocoJson.decodeFromString<TranslateRequest>(String(req.body.toByteArray()))
        respond(CocoJson.encodeToString(TranslateResponse(body.target, body.texts.map { Translated(answer(it), from) })), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
      },
      auth = null,
    ),
    "translate",
  )

  private fun prefs(block: TranslationPrefs.() -> Unit = {}) = TranslationPrefs(MemoryKeyValueStore(), "en").apply(block)

  @Test fun translatesWhenARuleMatchesAndKeepsTheName() = runBlocking {
    val out = PushTranslation.translate(item, client(), prefs { setLanguage("hy", Rule.Always) }, "sms:1", title = false)
    assertEquals("<${item.snippet}>", out?.snippet)
    assertEquals("Mom", out?.title)
  }

  @Test fun aMailSubjectIsTextToo() = runBlocking {
    val mail = item.copy(title = "Շնորհակալություն ձեր օգնության համար")
    val out = PushTranslation.translate(mail, client(), prefs { setContact("mail:a@b.c", Rule.Always) }, "mail:a@b.c", title = true)
    assertEquals("<${mail.title}>", out?.title)
    assertEquals("<${mail.snippet}>", out?.snippet)
  }

  @Test fun noRuleMeansNoCallAndNoChange() = runBlocking {
    assertNull(PushTranslation.translate(item, client(), prefs(), "sms:1", title = false))
    assertEquals(0, calls)
  }

  @Test fun aLanguageThePhoneCantTellIsLeftToTheServer() = runBlocking {
    val latin = item.copy(snippet = "Duq uneq 1 bac toxnvac zang")
    assertNull(PushTranslation.translate(latin, client(), prefs(), "sms:1", title = false))
    assertEquals(0, calls) // no language is always translated: nothing to find out
    val armenian = prefs { setLanguage("hy", Rule.Always) }
    assertEquals("<${latin.snippet}>", PushTranslation.translate(latin, client(), armenian, "sms:1", title = false)?.snippet)
    from = "ru"
    assertNull(PushTranslation.translate(latin, client(), armenian, "sms:1", title = false))
  }

  @Test fun aFailureLeavesTheOriginal() = runBlocking {
    failing = true
    assertNull(PushTranslation.translate(item, client(), prefs { setContact("sms:1", Rule.Always) }, "sms:1", title = false))
  }

  @Test fun theOriginalStaysWithTheTranslation() = runBlocking {
    val out = PushTranslation.translate(item, client(), prefs { setContact("sms:1", Rule.Always) }, "sms:1", title = false)!!
    assertEquals(true, PushTranslation.isTranslated(out))
    assertEquals(item, PushTranslation.original(out))
    assertEquals(item, PushTranslation.original(item))
  }

  /** The translation of [text] into [answer], as a notification of an always-translated sender. */
  private fun translated(text: String, answer: String, target: String = "en") = runBlocking {
    this@PushTranslationTest.answer = { answer }
    PushTranslation.translate(item.copy(snippet = text), client(), prefs { setTarget(target); setContact("sms:1", Rule.Always) }, "sms:1", title = false)
  }

  @Test fun aOneTimeCodeStaysRecognisable() {
    // English to Armenian: the word "code" is gone, the button must not be.
    val out = translated("Your code is 482913", "Ձեր կոդն է 482913", target = "hy")!!
    assertEquals("Ձեր կոդն է 482913\nCode: 482913", out.snippet)
    assertEquals("482913", OneTimeCode.find(out.text))
    // The other way the translation makes it recognisable, Persian digits included.
    assertEquals("482913", OneTimeCode.find(translated("کد شما ۴۸۲۹۱۳ است", "Your code is 482913")!!.text))
  }

  @Test fun aChangedCodeIsNeverShown() {
    assertNull(translated("Your code is 482913", "Ձեր code 482931", target = "hy"))
    assertNull(translated("کد شما ۴۸۲۹۱۳ است", "Your code is 482931"))
  }
}

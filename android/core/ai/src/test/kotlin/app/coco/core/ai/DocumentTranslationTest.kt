package app.coco.core.ai

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTranslationTest {
  private val mail = Document("Շնորհակալություն ձեր պատվերի համար", html = "<p>Բարև, ձեր <b>պատվերը</b> ճանապարհին է։</p>")
  private val requests = mutableListOf<DocumentRequest>()

  /** What the server was asked the language of. */
  private val samples = mutableListOf<String>()
  private var error: Pair<HttpStatusCode, String>? = null
  private var from = "hy"
  private var truncated = false

  /** While set, the server doesn't answer. */
  private var gate: CompletableDeferred<Unit>? = null

  private val client = TranslateClient(
    CocoHttp.client(
      baseUrl = { "https://example.test/" },
      engine = MockEngine { req ->
        if (req.url.encodedPath == "/api/translate") {
          val r = CocoJson.decodeFromString<TranslateRequest>(String(req.body.toByteArray())).also { samples += it.texts }
          return@MockEngine respond(CocoJson.encodeToString(TranslateResponse(r.target, r.texts.map { Translated("<$it>", from) })), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        assertEquals("/api/translate/document", req.url.encodedPath)
        val r = CocoJson.decodeFromString<DocumentRequest>(String(req.body.toByteArray())).also { requests += it }
        gate?.await()
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        error?.let { (status, body) -> return@MockEngine respond(body, status, json) }
        val n = requests.size
        respond(CocoJson.encodeToString(DocumentTranslated(r.target, from, r.subject?.let { "$n $it" }, r.html?.let { "$n $it" }, r.text?.let { "$n $it" }, truncated)), HttpStatusCode.OK, json)
      },
      auth = null,
    ),
    "api/translate",
  )
  private val prefs = TranslationPrefs(MemoryKeyValueStore(), defaultTarget = "en")

  private fun TestScope.make(contact: String? = "mail:a@b.c") = DocumentTranslation(client, prefs, this, contact)

  /** The client runs on its own dispatcher (like on a phone): wait, in real time, until the translating is over. */
  private suspend fun settle(t: DocumentTranslation) = withContext(Dispatchers.Default) {
    withTimeout(5_000) { delay(5); while (t.busy) delay(5) }
  }

  @Test fun offersThenTranslatesOnceAndSwitchesBackAndForthWithoutTheServer() = runTest {
    val t = make()
    t.update(mail)
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
    assertNull(t.shown)
    assertEquals(0, requests.size)
    t.translate()
    assertTrue(t.busy)
    settle(t)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    assertEquals("1 ${mail.html}", t.shown?.html)
    assertEquals("1 ${mail.subject}", t.shown?.subject)
    assertEquals(DocumentRequest("en", mail.subject, html = mail.html), requests.single())
    t.showOriginal()
    assertNull(t.shown)
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
    t.translate()
    settle(t)
    assertEquals("1 ${mail.html}", t.shown?.html)
    assertEquals(1, requests.size)
  }

  @Test fun openedAgainItComesFromMemory() = runTest {
    prefs.setContact("mail:a@b.c", Rule.Always)
    make().also { it.update(mail); settle(it) }
    val again = make()
    again.update(mail)
    settle(again)
    assertEquals("1 ${mail.html}", again.shown?.html)
    assertEquals(1, requests.size)
  }

  @Test fun retranslateKeepsTheOldOneUntilTheNewOneIsHere() = runTest {
    val t = make()
    t.update(mail)
    t.translate()
    settle(t)
    gate = CompletableDeferred()
    t.retranslate()
    assertTrue(t.busy)
    assertEquals("1 ${mail.html}", t.shown?.html)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    gate?.complete(Unit)
    settle(t)
    assertEquals("2 ${mail.html}", t.shown?.html)
    assertEquals(listOf(false, true), requests.map { it.fresh })
    // The new one replaced the old in memory too.
    assertEquals("2 ${mail.html}", client.document(mail, "en").html)
  }

  @Test fun aFailedRetranslationKeepsTheOldOneAndRetryAsksAgain() = runTest {
    val t = make()
    t.update(mail)
    t.translate()
    settle(t)
    error = HttpStatusCode.BadGateway to """{"error":"ai_unavailable"}"""
    t.retranslate()
    settle(t)
    assertEquals(TranslationPhase.Failed("hy", "the translation service isn't answering, or its usage limit is reached"), t.phase)
    assertEquals("1 ${mail.html}", t.shown?.html)
    error = null
    t.retry()
    settle(t)
    assertEquals("3 ${mail.html}", t.shown?.html)
    assertEquals(listOf(false, true, true), requests.map { it.fresh })
  }

  @Test fun failuresAreSaidInWords() = runTest {
    val t = make()
    t.update(mail)
    error = HttpStatusCode.BadGateway to """{"error":"ai_unavailable"}"""
    t.translate()
    settle(t)
    assertEquals(TranslationPhase.Failed("hy", "the translation service isn't answering, or its usage limit is reached"), t.phase)
    assertNull(t.shown)
    assertEquals("the server can't be reached", Translation.problem(java.net.UnknownHostException("x")))
  }

  @Test fun showOriginalWhileTranslatingStopsIt() = runTest {
    val t = make()
    t.update(mail)
    gate = CompletableDeferred()
    t.translate()
    withContext(Dispatchers.Default) { withTimeout(5_000) { while (requests.isEmpty()) delay(5) } }
    t.dismiss()
    settle(t)
    assertEquals(TranslationPhase.Idle, t.phase)
    assertNull(t.shown)
  }

  @Test fun closingTheBarAtOnceTakesThePillAway() = runTest {
    val t = make()
    t.update(mail)
    for (close in listOf(t::showOriginal, t::dismiss)) {
      t.translate()
      close() // before the translating got to run
      assertEquals(false, t.busy)
    }
    settle(t)
    assertNull(t.shown)
    assertEquals(0, requests.size)
  }

  @Test fun rulesDecide() = runTest {
    prefs.setLanguage("hy", Rule.Always)
    val auto = make()
    auto.update(mail)
    settle(auto)
    assertEquals("1 ${mail.html}", auto.shown?.html)

    auto.setContactRule(Rule.Never)
    assertNull(auto.shown)
    val never = make()
    never.update(mail)
    assertEquals(TranslationPhase.Idle, never.phase)
    // The sender's rule wins over the language's; another sender is still translated.
    val other = make("mail:x@y.z")
    other.update(mail)
    settle(other)
    assertEquals(TranslationPhase.Translated("hy"), other.phase)
  }

  @Test fun aTextTooShortToTellIsTranslatedForAnAlwaysSender() = runTest {
    val short = Document(text = "Merci !")
    val ask = make()
    ask.update(short)
    assertEquals(TranslationPhase.Idle, ask.phase)
    // Still asking the server for the language, it would translate too once the rule says so.
    ask.dismiss()

    prefs.setContact("mail:a@b.c", Rule.Always)
    from = "fr"
    val t = make()
    t.update(short)
    assertEquals(TranslationPhase.Working(null), t.phase)
    settle(t)
    assertEquals(TranslationPhase.Translated("fr"), t.phase)
    assertEquals("1 Merci !", t.shown?.text)

    // The server says it was English all along: no bar.
    from = "en"
    val english = make()
    english.update(Document(text = "Thx !"))
    settle(english)
    assertEquals(TranslationPhase.Idle, english.phase)
  }

  @Test fun anotherTargetChosenInSettingsAppliesWhenTheScreenComesBack() = runTest {
    val t = make()
    t.update(mail)
    t.translate()
    settle(t)
    prefs.setTarget("fa")
    t.update(mail)
    settle(t)
    assertEquals("fa", t.shown?.target)
    prefs.setTarget("hy")
    t.update(mail)
    assertEquals(TranslationPhase.Idle, t.phase)
    assertNull(t.shown)
  }

  @Test fun aTruncatedAnswerSaysSo() = runTest {
    truncated = true
    val t = make()
    t.update(mail)
    assertEquals(false, t.truncated)
    t.translate()
    settle(t)
    assertEquals(true, t.truncated)
  }

  @Test fun withoutASenderThereIsNoSenderRule() = runTest {
    val t = make(contact = null)
    t.update(mail)
    t.setContactRule(Rule.Always)
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
    assertTrue(prefs.settings.value.contacts.isEmpty())
  }

  @Test fun automaticFollowsOnlyAlwaysRules() = runTest {
    assertNull(DocumentTranslation.automatic(client, prefs, "mail:a@b.c", mail))
    assertEquals(0, requests.size)
    prefs.setLanguage("hy", Rule.Always)
    assertEquals("1 ${mail.html}", DocumentTranslation.automatic(client, prefs, "mail:a@b.c", mail)?.html)
    error = HttpStatusCode.BadGateway to "{}"
    assertNull(DocumentTranslation.automatic(client, prefs, "mail:a@b.c", mail.copy(subject = "Բարև ձեզ")))
  }

  private val latin = Document("Patvery", text = "Barev dzez, dzer patvery chanaparhin e. " + "Shat shnorhakalutyun ".repeat(100))

  @Test fun aLanguageThePhoneCantTellIsAskedForByItsBeginning() = runTest {
    val t = make()
    t.update(latin)
    awaitPhase(t) { it == TranslationPhase.Offer("hy") }
    assertEquals(listOf(1000, 7), samples.map { it.length })
    assertEquals(0, requests.size)
  }

  @Test fun withoutABarItIsAskedForOnlyWhenALanguageIsAlwaysTranslated() = runTest {
    assertNull(DocumentTranslation.automatic(client, prefs, "mail:a@b.c", latin))
    assertEquals(0, samples.size)
    prefs.setLanguage("hy", Rule.Always)
    assertEquals("1 ${latin.text}", DocumentTranslation.automatic(client, prefs, "mail:a@b.c", latin)?.text)
  }

  private suspend fun awaitPhase(t: DocumentTranslation, reached: (TranslationPhase) -> Boolean) = withContext(Dispatchers.Default) {
    withTimeout(5_000) { while (!reached(t.phase)) delay(5) }
  }

  private fun Document.language() = LanguageDetector.dominant(words())

  @Test fun quotesDontDecideTheLanguage() {
    val english = "On Monday Ana wrote:\n> Hello, are you coming to the party with us tonight? It is for the whole team.\n> See you there, and please bring the cake that you promised to us."
    assertEquals("hy", Document(text = "Այո, կգամ երեկոյան։\n\n$english").language())
    assertEquals("hy", Document(text = "Այո, կգամ երեկոյան։\n\n-----Original Message-----\nFrom: Ana\nHello, are you coming to the party with us tonight? It is for the whole team.").language())
    val quote = "<blockquote>Hello, are you coming to the party with us tonight? <blockquote>It is for the whole team, and you</blockquote></blockquote>"
    assertEquals("hy", Document(html = "<div>Այո, կգամ երեկոյան։</div>$quote").language())
    // Nothing but a quote: then it is what the mail says.
    assertEquals("en", Document(text = english).language())
    assertEquals("en", Document(html = "Ok $quote").language())
  }

  @Test fun htmlIsReadWithoutItsCode() {
    val html = "<style>.the .and .you .that{color:red}</style><script>the and you that this with</script><p>Բարև, ինչպես ես?</p>"
    assertEquals("hy", Document(html = html).language())
  }

  @Test fun picturesInsideTheMailDontDecideTheLanguage() {
    // As the server sends a mail with an attached picture: 300 KB of letters in one tag, before the text.
    assertEquals("hy", Document(html = "<img src=\"${picture(300_000)}\"><p>Բարև, ինչպես ես այսօր?</p>").language())
  }

  @Test fun aReplyBetweenTwoQuotesDecidesTheLanguage() {
    val quote = "<blockquote>Hello, are you coming to the party with us tonight?</blockquote>"
    assertEquals("hy", Document(html = "$quote<p>Այո, կգամ երեկոյան։</p>$quote<p>Եվ կբերեմ տորթը։</p>$quote").language())
  }

  @Test(timeout = 5_000) fun aMailMadeOfOpenTagsIsReadInNoTime() {
    for (tag in listOf("<blockquote>", "<style>", "<!--", "<")) Document(html = tag.repeat(200_000 / tag.length)).language()
  }

  @Test fun picturesStayOnThePhone() = runTest {
    val big = picture(3_000_000)
    val doc = Document(html = "<p>Բարև, ինչպես ես?</p><img src=\"$big\"><img src='${picture(2_000)}'>")
    val answer = client.document(doc, "en")
    assertEquals("1 ${doc.html}", answer.html)
    assertTrue("${requests.single().html?.length} characters sent", requests.single().html!!.length < 200)
    // Opened again from memory, the pictures are there too.
    assertEquals(answer, client.document(doc, "en"))
    assertEquals(1, requests.size)
  }

  @Test fun anotherTargetChosenWhileTranslatingIsNotIgnored() = runTest {
    val t = make()
    t.update(mail)
    gate = CompletableDeferred()
    t.translate()
    prefs.setTarget("fa")
    t.update(mail) // back from the settings
    gate?.complete(Unit)
    settle(t)
    assertEquals("fa", t.shown?.target)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
  }

  @Test fun theMailsOwnLanguageChosenAsTargetClosesTheBarInEveryState() = runTest {
    // Offered again after "Show original", failed, and still translating.
    val original = make().also { it.update(mail); it.translate(); settle(it); it.showOriginal() }
    error = HttpStatusCode.BadGateway to "{}"
    val failed = make().also { it.update(mail); it.retranslate(); settle(it) }
    assertTrue(failed.phase is TranslationPhase.Failed)
    error = null
    gate = CompletableDeferred()
    val working = make().also { it.update(mail); it.retranslate() }
    prefs.setTarget("hy")
    for (t in listOf(original, failed, working)) {
      t.update(mail)
      assertEquals(TranslationPhase.Idle, t.phase)
      assertNull(t.shown)
    }
    gate?.complete(Unit)
    settle(working)
    assertEquals(TranslationPhase.Idle, working.phase)
  }

  @Test fun afterAFailedRetranslationTheOriginalIsStillReachable() = runTest {
    val t = make()
    t.update(mail)
    assertEquals(false, t.answered)
    t.translate()
    settle(t)
    error = HttpStatusCode.BadGateway to "{}"
    t.retranslate()
    settle(t)
    assertTrue(t.answered)
    t.showOriginal()
    assertNull(t.shown)
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
  }

  private fun picture(letters: Int) = "data:image/png;base64," + "de/the+la".repeat(letters / 9)
}

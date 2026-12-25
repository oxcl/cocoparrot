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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTranslationTest {
  private val armenian = listOf("Բարև, ինչպես ես? Վաղը կհանդիպենք։", "Շատ լավ, շնորհակալություն")
  private var calls = 0
  private var failing = false
  private var from = "hy"
  private val gates = HashMap<String, CompletableDeferred<Unit>>()
  private val asked = mutableListOf<String>()

  /** A conversation short enough to be on the screen whole. */
  private fun ConversationTranslation.whole(texts: List<String>) {
    show(texts)
    update(texts)
  }

  private val sent = SentTranslations(MemoryKeyValueStore())
  private lateinit var client: TranslateClient

  private fun TestScope.make(prefs: TranslationPrefs, memory: TranslationMemory = TranslationMemory()): ConversationTranslation {
    val engine = MockEngine { req ->
      calls++
      if (failing) return@MockEngine respond("""{"error":"ai_unavailable"}""", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "application/json"))
      val body = CocoJson.decodeFromString<TranslateRequest>(String(req.body.toByteArray()))
      synchronized(asked) { asked += body.texts }
      gates[body.texts.first()]?.await()
      respond(
        CocoJson.encodeToString(TranslateResponse(body.target, body.texts.map { Translated("<$it>", from) })),
        HttpStatusCode.OK,
        headersOf(HttpHeaders.ContentType, "application/json"),
      )
    }
    client = TranslateClient(CocoHttp.client(baseUrl = { "https://example.test/" }, engine = engine, auth = null), "translate", memory)
    return ConversationTranslation(client, prefs, sent, this, "sms:1")
  }

  /** The client runs on its own dispatcher (like on a phone): wait, in real time, until the translating is over. */
  private suspend fun settle(t: ConversationTranslation) = withContext(Dispatchers.Default) {
    withTimeout(5_000) { delay(5); while (t.phase is TranslationPhase.Working || t.busy) delay(5) }
  }

  private fun prefs() = TranslationPrefs(MemoryKeyValueStore(), defaultTarget = "en")

  private val latin = listOf("Duq uneq 2 bac toxnvac zang:\n+37400000000 (2) 15:08 07.12", "Duq uneq 1 bac toxnvac zang:\n+37400000000 (1) 18:11 12.12")

  /** Waits for the quiet question which language it is. */
  private suspend fun ConversationTranslation.reaches(wanted: TranslationPhase) = withContext(Dispatchers.Default) {
    withTimeout(5_000) { while (phase != wanted) delay(5) }
  }

  @Test fun armenianInLatinLettersIsOfferedOnceTheServerSaidWhatItIs() = runTest {
    val memory = TranslationMemory()
    val p = prefs()
    val t = make(p, memory)
    t.whole(latin)
    assertEquals(TranslationPhase.Idle, t.phase)
    t.reaches(TranslationPhase.Offer("hy"))
    assertEquals(1, calls)
    t.translate() // what told the language is translated already
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    assertEquals("<${latin[0]}>", t.translated(latin[0]))
    assertEquals(1, calls)

    p.setContact("sms:1", null)
    val again = make(p, memory)
    again.whole(latin)
    assertEquals(TranslationPhase.Offer("hy"), again.phase) // at once
    assertEquals(1, calls)
  }

  @Test fun aRuleForTheLanguageHoldsInLatinLettersToo() = runTest {
    val t = make(prefs().apply { setLanguage("hy", Rule.Always) })
    t.whole(latin)
    t.reaches(TranslationPhase.Translated("hy"))
  }

  @Test fun oneEnglishMessageDoesntHideTheOthers() = runTest {
    val t = make(prefs())
    t.whole(latin + "Hello, are you coming?")
    t.reaches(TranslationPhase.Offer("hy"))
    assertEquals(latin.toSet(), asked.toSet())
  }

  @Test fun onlyTheNewestAreAskedAbout() = runTest {
    val t = make(prefs())
    t.whole(List(10) { "Barev Ani jan $it" })
    t.reaches(TranslationPhase.Offer("hy"))
    assertEquals(listOf("Barev Ani jan 9", "Barev Ani jan 8", "Barev Ani jan 7"), asked)
  }

  @Test fun unknownTextInTheTargetLanguageOrAFailureShowsNoBar() = runTest {
    from = "en"
    val english = make(prefs())
    english.whole(listOf("See you tomorrow"))
    withContext(Dispatchers.Default) { withTimeout(5_000) { while (english.sourceLanguage == null) delay(5) } }
    assertEquals(TranslationPhase.Idle, english.phase)
    failing = true
    val offline = make(prefs())
    offline.whole(latin)
    withContext(Dispatchers.Default) { withTimeout(5_000) { while (calls < 2) delay(5) }; delay(50) }
    assertEquals(TranslationPhase.Idle, offline.phase)
  }

  @Test fun theServerIsntAskedWhereTheAnswerWouldChangeNothing() = runTest {
    make(prefs().apply { setContact("sms:1", Rule.Never) }).whole(latin)
    make(prefs().apply { setOffer(false) }).whole(latin)
    make(prefs()).whole(listOf("ok", "G-641458", "12:30"))
    withContext(Dispatchers.Default) { delay(50) }
    assertEquals(0, calls)
  }

  @Test fun offersThenTranslatesThenShowsTheOriginal() = runTest {
    val t = make(prefs())
    t.whole(armenian)
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
    assertNull(t.translated(armenian[0]))
    t.translate()
    settle(t)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    assertEquals("<${armenian[0]}>", t.translated(armenian[0]))
    t.showOriginal()
    assertNull(t.translated(armenian[0]))
    t.whole(armenian) // a refresh doesn't re-offer after the user went back to the original... it keeps the offer
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
  }

  @Test fun alreadyInTheTargetLanguageShowsNothing() = runTest {
    val t = make(prefs())
    t.whole(listOf("Hello, are you coming to the party with us tonight?"))
    assertEquals(TranslationPhase.Idle, t.phase)
    assertEquals(0, calls)
  }

  @Test fun alwaysRulesTranslateAtOnceAndNeverRulesStayQuiet() = runTest {
    val p = prefs()
    p.setLanguage("hy", Rule.Always)
    val t = make(p)
    t.whole(armenian)
    settle(t)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)

    val n = prefs().also { it.setContact("sms:1", Rule.Never) }
    val quiet = make(n)
    quiet.whole(armenian)
    assertEquals(TranslationPhase.Idle, quiet.phase)
  }

  @Test fun theBarMenuChoicesAreSavedAndApplied() = runTest {
    val p = prefs()
    val t = make(p)
    t.whole(armenian)
    t.setLanguageRule(Rule.Always)
    settle(t)
    assertEquals(Rule.Always, p.settings.value.languages["hy"])
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    t.setContactRule(Rule.Never)
    assertEquals(Rule.Never, p.settings.value.contacts["sms:1"])
    assertEquals(TranslationPhase.Idle, t.phase)
  }

  @Test fun newMessagesAreTranslatedWhileTranslated() = runTest {
    val t = make(prefs())
    t.whole(armenian)
    t.translate()
    settle(t)
    val more = armenian + "Կտեսնվենք վաղը, բարի գիշեր"
    t.whole(more)
    settle(t)
    assertEquals("<${more[2]}>", t.translated(more[2]))
    assertEquals(2, calls)
  }

  @Test fun retranslateAsksAgainAndShowsTheBusyPill() = runTest {
    val t = make(prefs())
    t.whole(armenian)
    t.translate()
    settle(t)
    assertEquals(false, t.busy)
    t.retranslate(listOf(armenian[0]))
    assertEquals(true, t.busy)
    assertEquals(TranslationPhase.Translated("hy"), t.phase) // the bar stays; only the pill shows
    settle(t)
    assertEquals(false, t.busy)
    assertEquals(2, calls)
    assertEquals("<${armenian[0]}>", t.translated(armenian[0]))
  }

  @Test fun aFailureLaterKeepsWhatWasTranslated() = runTest {
    val t = make(prefs())
    t.whole(armenian)
    t.translate()
    settle(t)
    failing = true
    t.whole(armenian + "Կտեսնվենք վաղը, բարի գիշեր")
    settle(t)
    assertEquals(true, t.phase is TranslationPhase.Failed)
    assertEquals("<${armenian[0]}>", t.translated(armenian[0]))
  }

  @Test fun pressingTranslateIsRememberedUntilShowOriginal() = runTest {
    val p = prefs()
    val first = make(p)
    first.whole(armenian)
    first.translate()
    settle(first)
    assertEquals(true, p.settings.value.autoTranslates("hy", "sms:1")) // what notifications go by
    assertEquals(false, p.settings.value.autoTranslates("hy", "sms:2"))

    val again = make(p)
    again.whole(armenian)
    settle(again)
    assertEquals(TranslationPhase.Translated("hy"), again.phase)
    again.dismiss() // only closes the bar
    assertEquals(Rule.Always, p.settings.value.contacts["sms:1"])
    again.showOriginal()

    val last = make(p)
    last.whole(armenian)
    assertEquals(TranslationPhase.Offer("hy"), last.phase)
    assertEquals(false, p.settings.value.autoTranslates("hy", "sms:1"))
  }

  @Test fun neverForTheLanguageAlsoEndsWhatWasRemembered() = runTest {
    val p = prefs()
    val t = make(p)
    t.whole(armenian)
    t.translate()
    settle(t)
    t.setLanguageRule(Rule.Never)
    val again = make(p)
    again.whole(armenian)
    assertEquals(TranslationPhase.Idle, again.phase)
  }

  /** A chat that is translated, with where its messages go. */
  private suspend fun TestScope.translated(p: TranslationPrefs) = make(p).also {
    it.whole(armenian)
    it.translate()
    settle(it)
  }

  private val typed = "See you tomorrow at the office"
  private val out = mutableListOf<String>()

  @Test fun sendingAsksWithTheTranslationAndKeepsWhatWasTyped() = runTest {
    val p = prefs()
    val t = translated(p)
    t.send(typed) { out += it }
    assertEquals(Outgoing(typed, "hy", asks = true), t.outgoing)
    until { t.outgoing?.translation != null }
    assertEquals(emptyList<String>(), out)
    t.sendTranslated(remember = false)
    assertEquals(listOf("<$typed>"), out)
    assertNull(t.outgoing)
    assertEquals(typed, t.typedFor("<$typed>"))
    assertNull(t.sendChoice)
    t.send(typed) { out += it }
    t.sendAsTyped(remember = false) // no need to wait for the translation
    assertEquals(listOf("<$typed>", typed), out)
    t.send(typed) { out += it }
    t.cancelSending()
    settle(t)
    assertEquals(2, out.size)
    t.showOriginal()
    assertNull(t.typedFor("<$typed>"))
  }

  /** In real time: the test clock would jump over the time a reply may take. */
  private suspend fun reply(typed: String, p: TranslationPrefs, contact: String) = withContext(Dispatchers.Default) { replyText(typed, client, p, sent, contact) }

  @Test fun aRememberedChoiceDoesNotAskAndHoldsForNotificationReplies() = runTest {
    val p = prefs()
    val t = translated(p)
    t.send(typed) { out += it }
    until { t.outgoing?.translation != null }
    t.sendTranslated(remember = true)
    t.send("Good night to you and the family") { out += it }
    assertEquals(false, t.outgoing?.asks)
    until { out.size == 2 }
    assertEquals("<Good night to you and the family>", out[1])
    assertEquals("<On my way to you>", reply("On my way to you", p, "sms:1"))
    assertEquals("On my way to you", reply("On my way to you", p, "sms:2"))

    failing = true
    assertEquals(true, runCatching { reply("Are you there yet?", p, "sms:1") }.exceptionOrNull()?.message?.contains("Are you there yet?"))
    t.send("Are you there yet?") { out += it }
    until { t.outgoing?.error != null }
    assertEquals(true, t.outgoing?.asks) // it is shown, not sent
    assertEquals(2, out.size)
    failing = false
    t.retrySending()
    until { t.outgoing?.translation != null }
    t.sendAsTyped(remember = true)
    t.send("Are you coming with us?") { out += it }
    assertEquals("Are you coming with us?", out.last())
    t.forgetSendChoice()
    t.send("Are you coming with us?") { out += it }
    assertEquals(true, t.outgoing?.asks)
    t.cancelSending()
  }

  @Test fun whatNeedsNoTranslationIsSentAtOnce() = runTest {
    val p = prefs()
    val t = make(p)
    t.whole(armenian)
    t.send(typed) { out += it } // not translated: the bar only offers
    t.translate()
    settle(t)
    for (text in listOf("👍", "12:30", "https://example.test/a", armenian[1])) t.send(text) { out += it }
    assertEquals(listOf(typed, "👍", "12:30", "https://example.test/a", armenian[1]), out)
  }

  @Test fun whatWasTypedSurvivesARestartAndIsBounded() {
    val kv = MemoryKeyValueStore()
    val first = SentTranslations(kv)
    repeat(SentTranslations.MAX + 5) { first.remember("s$it", "t$it") }
    val again = SentTranslations(kv)
    assertNull(again.typedFor("s4"))
    assertEquals("t5", again.typedFor("s5"))
    again.clear()
    assertNull(SentTranslations(kv).typedFor("s5"))
  }

  @Test fun aChatTranslatedBeforeOpensTranslatedWithoutTheServer() = runTest {
    val file = java.io.File.createTempFile("translations", null).also { it.deleteOnExit() }
    val p = prefs()
    val before = make(p, TranslationMemory(file))
    before.whole(long.takeLast(8))
    before.translate()
    settle(before)
    val asked = calls

    // The app was closed: only the file is left.
    val memory = TranslationMemory(file).also { it.ready() }
    val t = make(p, memory)
    t.open(long)
    assertEquals(TranslationPhase.Translated("hy"), t.phase) // at once: never "Translating…"
    assertEquals(false, t.busy)
    assertEquals("<${long.last()}>", t.translated(long.last()))
    t.update(long)
    t.show(long.takeLast(8))
    assertEquals(false, t.busy)
    assertEquals(asked, calls)
    t.show(long.takeLast(9)) // one more, never seen before
    assertEquals(true, t.busy)
    settle(t)
    assertEquals(asked + 1, calls)

    val offline = make(prefs(), memory)
    offline.open(long)
    assertEquals(TranslationPhase.Offer("hy"), offline.phase) // no rule: it still asks
  }

  @Test fun theMemoryIsBoundedSurvivesDamageAndForgets() = runTest {
    val file = java.io.File.createTempFile("translations", null).also { it.deleteOnExit() }
    val first = TranslationMemory(file, max = 10)
    repeat(25) { first.put("en", mapOf("t$it" to Translated("a$it", "hy"))) }
    file.appendText("\n{\"target\":\"en\",\"te") // the process died here
    val second = TranslationMemory(file, max = 10).also { it.ready() }
    assertEquals(Translated("a24", "hy"), second.known("t24", "en"))
    assertNull(second.known("t24", "de"))
    assertNull(second.known("t3", "en"))
    assertEquals(true, file.readLines().size <= 10)
    second.put("en", mapOf("a\nb" to Translated("c\nd", "hy")))
    assertEquals("c\nd", TranslationMemory(file, max = 10).also { it.ready() }.known("a\nb", "en")?.text)
    second.clear()
    assertNull(second.known("t24", "en"))
    assertEquals(false, file.exists())
  }

  @Test fun failureCanBeRetried() = runTest {
    val t = make(prefs())
    t.whole(armenian)
    failing = true
    t.translate()
    settle(t)
    assertEquals(TranslationPhase.Failed("hy", "the translation service isn't answering, or its usage limit is reached"), t.phase)
    assertNull(t.translated(armenian[0]))
    failing = false
    t.retry()
    settle(t)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
  }

  private val long = List(60) { "Սա երկար զրույցի հաղորդագրություն է, համարը $it" }

  @Test fun onlyWhatIsOnTheScreenIsTranslatedAndTheRestWhenScrolledTo() = runTest {
    val t = make(prefs())
    t.update(long)
    t.show(long.take(6))
    assertEquals(TranslationPhase.Offer("hy"), t.phase)
    assertEquals(0, calls)
    t.translate()
    settle(t)
    assertEquals(long.take(6).toSet(), asked.toSet())
    assertNull(t.translated(long[10]))
    t.show(long.subList(4, 10))
    settle(t)
    assertEquals(long.take(10), asked.sorted().sortedBy { long.indexOf(it) }) // none of them twice
    assertEquals("<${long[9]}>", t.translated(long[9]))
    t.show(long.take(6))
    settle(t)
    assertEquals(10, asked.size)
  }

  @Test fun scrollingWhileWaitingAsksAtOnceAndLosesNothing() = runTest {
    val t = make(prefs())
    t.update(long)
    t.show(long.take(2))
    val slow = CompletableDeferred<Unit>().also { gates[long[0]] = it }
    t.translate()
    until { long[0] in asked }
    t.show(long.subList(20, 22))
    until { t.translated(long[21]) != null } // although the first is still on its way
    assertNull(t.translated(long[0]))
    slow.complete(Unit)
    settle(t)
    assertEquals("<${long[0]}>", t.translated(long[0]))
    assertEquals(4, asked.size)
  }

  @Test fun anAlwaysRuleWaitsForTheScreen() = runTest {
    val t = make(prefs().also { it.setLanguage("hy", Rule.Always) })
    t.update(long)
    assertEquals(TranslationPhase.Working("hy"), t.phase)
    t.show(long.take(3))
    settle(t)
    assertEquals(TranslationPhase.Translated("hy"), t.phase)
    assertEquals(3, asked.size)
  }

  @Test fun theRowsOnTheScreenComeFirstThenTwoOnEachSide() {
    val rows = List(10) { TranslatableRow(it, if (it == 4) null else "t$it") } // 4 is one's own
    assertEquals(listOf("t3", "t5", "t6", "t7", "t1", "t2"), wanted(rows, setOf(3, 4, 5)))
    assertEquals(listOf("t0", "t1", "t2"), wanted(rows, setOf("pending", 0)))
    assertEquals(emptyList<String>(), wanted(rows, setOf("pending")))
  }

  private suspend fun until(done: () -> Boolean) = withContext(Dispatchers.Default) { withTimeout(5_000) { while (!synchronized(asked) { done() }) delay(5) } }
}

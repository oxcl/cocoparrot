package app.coco.mail

import app.coco.core.ai.Document
import app.coco.core.ai.DocumentRequest
import app.coco.core.ai.DocumentTranslated
import app.coco.core.ai.PushTranslation
import app.coco.core.ai.Rule
import app.coco.core.ai.TranslateRequest
import app.coco.core.ai.TranslateResponse
import app.coco.core.ai.Translated
import app.coco.core.ai.TranslationPrefs
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemJson
import app.coco.core.network.CocoJson
import app.coco.core.push.CocoNotifier
import app.coco.core.push.PushPayload
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A mail push from the message Firebase delivers to what is posted for it; only the server and Android are fake. */
class MailTranslationTest {
  private val prefs = TranslationPrefs(MemoryKeyValueStore(), defaultTarget = "en")
  private val sent = mutableListOf<List<String>>()
  private val documents = mutableListOf<DocumentRequest>()
  private var failing = false
  private var answer: (String) -> String = { "EN $it" }

  /** Runs while the server translates. */
  private var meanwhile: () -> Unit = {}

  private val api = MailApi("https://mail.test", null, MockEngine { req ->
    val json = headersOf(HttpHeaders.ContentType, "application/json")
    val body = String(req.body.toByteArray())
    meanwhile()
    when {
      failing -> respond("""{"error":"ai_unavailable"}""", HttpStatusCode.BadGateway, json)
      req.url.encodedPath == "/api/translate" -> {
        val r = CocoJson.decodeFromString<TranslateRequest>(body).also { sent += it.texts }
        respond(CocoJson.encodeToString(TranslateResponse(r.target, r.texts.map { Translated(answer(it), "hy") })), headers = json)
      }
      req.url.encodedPath == "/api/translate/document" -> {
        val r = CocoJson.decodeFromString<DocumentRequest>(body).also { documents += it }
        respond(CocoJson.encodeToString(DocumentTranslated(r.target, "hy", r.subject, r.html?.replace("Բարև", "Hello"), r.text?.let { "EN $it" })), headers = json)
      }
      else -> error("Unexpected call ${req.url}")
    }
  })
  
  /** What was posted, in order: the item and whether it only updates the notification. */
  private val posted = mutableListOf<Pair<CocoItem, Boolean>>()
  private val mail = MailNotifications(api.translate, prefs) { item, update -> posted += item to update }

  private val subject = "Շնորհակալություն ձեր պատվերի համար"
  private val snippet = "Բարև, ձեր պատվերը ճանապարհին է և կհասնի վաղը"
  private fun push(vararg changes: Pair<String, String?>): CocoItem {
    val data = mapOf(
      "kind" to "item", "app" to "mail", "id" to "1:m9", "container" to "1", "containerName" to "me@example.test", "thread" to "1:t9",
      "date" to "1797858079000", "title" to subject, "who" to "\"Shop <3\" <News@Shop.AM>", "snippet" to snippet, "unread" to "true",
      "data" to """{"account_id":1,"id":"m9","thread_id":"t9","tier":"shops"}""",
    ) + changes
    return PushPayload.item(data.filterValues { it != null }.mapValues { it.value!! })!!
  }

  /** What MailPush does with a push; returns whether the translation was posted. */
  private fun arrive(item: CocoItem): Boolean = runBlocking {
    mail.show(item)
    mail.translate(item)
  }

  @Test fun withoutARuleTheOriginalStaysAndNothingIsSent() {
    assertFalse(arrive(push()))
    assertEquals(listOf(push() to false), posted)
    assertTrue(sent.isEmpty())
  }

  @Test fun anAlwaysLanguageTranslatesTheNotificationInPlace() {
    prefs.setLanguage("hy", Rule.Always)
    var before = emptyList<Pair<CocoItem, Boolean>>()
    meanwhile = { before = posted.toList() }
    assertTrue(arrive(push()))
    assertEquals(listOf(push() to false), before) // the original was there while the server worked
    val (item, update) = posted.last()
    assertEquals(2, posted.size)
    assertTrue(update)
    assertEquals("EN $subject", item.title)
    assertEquals("EN $snippet", item.snippet)
    assertEquals(push().thread, item.thread) // the same notification
    assertEquals(push().who, item.who)
    assertEquals(listOf(listOf(subject, snippet)), sent) // one call
  }

  @Test fun anAlwaysSenderIsFoundWhateverTheNameAndCase() {
    prefs.setContact(senderKey("news@shop.am")!!, Rule.Always)
    assertTrue(arrive(push()))
    assertEquals("EN $subject", posted.last().first.title)
  }

  @Test fun neverForTheSenderWinsOverTheLanguage() {
    prefs.setLanguage("hy", Rule.Always)
    prefs.setContact("mail:news@shop.am", Rule.Never)
    assertFalse(arrive(push()))
    assertTrue(sent.isEmpty())
  }

  @Test fun previewsOffLeaveNothingToTranslate() {
    prefs.setLanguage("hy", Rule.Always)
    assertFalse(arrive(push("title" to null, "who" to null, "snippet" to null)))
    assertEquals(1, posted.size)
    assertTrue(sent.isEmpty())
  }

  @Test fun aFailureLeavesTheOriginal() {
    prefs.setLanguage("hy", Rule.Always)
    failing = true
    assertFalse(arrive(push()))
    assertEquals(listOf(push() to false), posted)
  }

  @Test fun theCopyButtonOfACodeSurvives() {
    prefs.setTarget("hy")
    prefs.setLanguage("en", Rule.Always)
    answer = { if ("482913" in it) "Ձեր կոդն է 482913, այն գործում է 10 րոպե" else "Մուտք" }
    assertTrue(arrive(push("title" to "Sign in to the shop", "snippet" to "Your code is 482913. It is valid for 10 minutes")))
    assertEquals(listOf(ItemAction.CopyCode, ItemAction.MarkRead, ItemAction.Peek), CocoNotifier.buttons(posted.last().first))
  }

  @Test fun peekShowsTheTranslationButTheMailStaysTheOriginal() {
    prefs.setLanguage("hy", Rule.Always)
    arrive(push())
    // As it travels in the notification's buttons.
    val item = ItemJson.decode(ItemJson.encode(posted.last().first))!!
    assertEquals("EN $snippet", item.snippet)
    assertTrue(PushTranslation.isTranslated(item))
    // What is stored, marked read or opened is the mail as it was written.
    val row = item.toMailItem()
    assertEquals(subject, row.subject)
    assertEquals(snippet, row.snippet)
    assertEquals("shops", row.tier)
    assertEquals(MailRef(1, "m9"), MailRef.of(item))
  }

  @Test fun theSnippetIsReadableBeforeItIsShownOrTranslated() {
    prefs.setLanguage("hy", Rule.Always)
    arrive(push("snippet" to "$snippet &#39;1&#39; &amp; 2"))
    assertEquals("$snippet '1' & 2", posted.first().first.snippet)
    assertEquals("$snippet '1' & 2", sent.single()[1])
  }

  @Test fun peekTranslatesTheWholeTextWhenARuleAsks() = runBlocking {
    val m = FullMessage(id = "m9", subject = subject, text = snippet, html = "<p>Բարև</p>")
    assertNull(translatedPeekBody(m, api.translate, prefs, "news@shop.am"))
    prefs.setContact("mail:news@shop.am", Rule.Always)
    assertEquals("EN $snippet", translatedPeekBody(m, api.translate, prefs, "Shop <news@shop.am>"))
    // Only HTML: the same request as the reading screen's.
    assertEquals("Hello", translatedPeekBody(m.copy(text = null), api.translate, prefs, "news@shop.am"))
    assertEquals(Document(subject, html = "<p>Բարև</p>"), m.document())
    assertEquals("<p>Բարև</p>", documents.last().html)
  }

  @Test fun addresses() {
    assertEquals("ana@example.test", emailOf("Ana <Ana@Example.test>"))
    assertEquals("ana@example.test", emailOf("\"Ana <3 \" <ana@example.test>"))
    assertEquals("ana@example.test", emailOf(" ANA@example.test "))
    assertEquals("ana@example.test", emailOf("ana@example.test (Ana)"))
    assertEquals("ana@example.test, bo@example.test", emailsOf("\"Petrosyan, Ana\" <ana@example.test>, Bo <bo@example.test>"))
    assertEquals("", emailsOf(null))
    assertNull(senderKey(" "))
    assertNull(senderKey(null))
  }

  @Test fun theSenderIsKnownEvenWhenTheNotificationDidNotSayIt() {
    // Previews off: the opened row has no sender, the mail itself has.
    val row = push("title" to null, "who" to null, "snippet" to null).toMailItem()
    assertNull(row.from_addr)
    assertEquals("mail:news@shop.am", senderKey(FullMessage(from = "Shop <News@shop.am>"), row))
    assertEquals("mail:a@b.c", senderKey(FullMessage(from = null), row.copy(from_addr = "a@b.c")))
  }

  @Test fun anImpossibleCharacterInASnippetIsHarmless() {
    arrive(push("snippet" to "a &#99999999; b"))
    assertEquals("a &#99999999; b", posted.single().first.snippet)
  }

  @Test fun theDocumentIsWhatTheScreenShows() {
    assertEquals(Document("s", html = "<p>x</p>"), FullMessage(subject = "s", text = "x", html = "<p>x</p>").document())
    assertEquals(Document(null, text = "x"), FullMessage(subject = " ", text = "x", html = " ").document())
    val signed = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\nhi\n-----BEGIN PGP SIGNATURE-----\nabc"
    assertEquals("hi", FullMessage(text = signed).document().text)
  }
}

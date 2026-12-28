package app.coco.core.cloud

import app.coco.core.auth.ServerUrls
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ServerSetupTest {
  private val cloudflare = FakeCloudflare()
  private val workers get() = cloudflare.workers
  private val changes get() = cloudflare.changes
  private val uploads get() = cloudflare.uploads

  private fun setup(version: Long = 2, takeOver: Boolean = false, signedInTo: ServerUrls? = null, ai: Boolean = true) =
    ServerSetup(CloudflareApi({ "token" }, cloudflare.engine), "acc", cloudflare.files(version, ai), takeOver = takeOver, signedInTo = signedInTo) { true }

  /** A Coco deployed with Wrangler, on domains of the person's own. */
  private fun byHand(database: String = "db") {
    workers["coco-auth"] = """[{"type":"secret_text","name":"PASSWORD_PEPPER"},{"type":"d1","name":"DB","id":"$database"}]"""
    workers["coco-birthday"] = """[{"type":"plain_text","name":"AT","text":"x"},{"type":"service","name":"AUTH","service":"coco-auth"},{"type":"d1","name":"DB","id":"$database"}]"""
    cloudflare.domains += mapOf("coco-auth" to "auth.me.example", "coco-birthday" to "birthday.me.example")
    cloudflare.migrated = listOf("1.sql")
  }

  private suspend fun refused(says: String, setup: ServerSetup, worker: String = "birthday") {
    try {
      setup.setUp(worker)
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, says in e.message!! && "Nothing was changed" in e.message!!)
    }
    assertEquals(emptyList<String>(), changes.filterNot { it.endsWith("/query") })
  }

  @Test fun aServerSetUpByHand_isTakenOver_withAllItHas() = runTest {
    byHand()
    val at = setup(takeOver = true, signedInTo = ServerUrls("https://auth.me.example", "https://birthday.me.example/")).setUp("birthday")
    assertEquals(ServerAddresses("https://auth.me.example", "https://birthday.me.example"), at)
    for ((name, upload) in uploads) {
      assertTrue(name, """"keep_bindings":["secret_text","plain_text"]""" in upload && """"name":"DB","id":"db"""" in upload && "COCO_BUNDLE" in upload)
      assertFalse(name, """"type":"secret_text"""" in upload)
    }
    assertEquals(setOf("coco-auth", "coco-birthday"), uploads.keys)
    assertTrue("https://auth.me.example https://birthday.me.example" in uploads.getValue("coco-birthday"))
    // No second address, no new database, and what was applied isn't applied again.
    assertFalse(changes.toString(), changes.any { it.endsWith("/subdomain") || it == "POST d1/database" })
    assertFalse(cloudflare.queries.any { "INSERT INTO d1_migrations" in it })
  }

  @Test fun whatWouldLoseSomething_isNotTakenOver() = runTest {
    byHand(database = "another")
    refused("another database", setup(takeOver = true))
    byHand()
    cloudflare.migrated = listOf("1.sql", "2.sql")
    refused("newer than this app", setup(takeOver = true))
    byHand()
    workers["coco-birthday"] = workers.getValue("coco-birthday").dropLast(1) + """,{"type":"queue","name":"JOBS"}]"""
    refused("doesn't know (JOBS)", setup(takeOver = true))
    byHand()
    refused("isn't on this Cloudflare account", setup(takeOver = true, signedInTo = ServerUrls("https://auth.me.example", "https://elsewhere.example")))
    refused("set up by hand", setup())
  }

  private fun made(worker: String, version: Long) = """[{"type":"plain_text","name":"COCO_BUNDLE","text":"$version $worker$version"},{"type":"plain_text","name":"COCO_WANTS","text":"[]"}]"""

  @Test fun setsUpBoth_andLeavesOutWhatIsNotThere() = runTest {
    val at = setup().setUp("birthday")
    assertEquals(ServerAddresses("https://coco-auth.me.workers.dev", "https://coco-birthday.me.workers.dev"), at)
    val birthday = uploads.getValue("coco-birthday")
    assertTrue(birthday.contains("https://coco-auth.me.workers.dev https://coco-birthday.me.workers.dev"))
    assertTrue(birthday.contains(""""service":"coco-auth""""))
    assertFalse(birthday.contains(""""type":"service","name":"CALENDAR""""))
    assertTrue(uploads.getValue("coco-auth").contains("secret_text"))
  }

  @Test fun aServerSetUpByHandIsLeftAlone() = runTest {
    workers["coco-auth"] = """[{"type":"secret_text","name":"PASSWORD_PEPPER"}]"""
    try {
      setup().setUp("birthday")
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message!!.contains("Nothing was changed"))
    }
    assertEquals(emptyList<String>(), changes)
    assertEquals(null, setup().isOutdated("birthday"))
  }

  @Test fun anOlderServerIsUpdated_withItsSecrets_aNewerOneIsNot() = runTest {
    workers["coco-auth"] = made("auth", 1)
    workers["coco-birthday"] = made("birthday", 3)
    assertEquals(true, setup().isOutdated("birthday"))
    setup().setUp("birthday")
    assertEquals(setOf("coco-auth"), uploads.keys)
    assertTrue(uploads.getValue("coco-auth").contains(""""keep_bindings":["secret_text","plain_text"]"""))
    assertFalse(uploads.getValue("coco-auth").contains(""""type":"secret_text""""))
  }

  @Test fun aiIsSetUpOnlyWhenAskedFor_withoutAnAddress_andKeptUpToDate() = runTest {
    setup().setUp("mail")
    assertFalse("coco-ai" in uploads)
    assertEquals(AiSetting(), setup().ai())
    setup().setAi("mail", AiPart.Text, AiChoice.Cloudflare, null) {}
    assertTrue(uploads.getValue("coco-ai").contains(""""type":"ai","name":"AI""""))
    assertTrue(changes.any { it.endsWith("coco-mail/subdomain") })
    assertFalse(changes.any { it.endsWith("coco-ai/subdomain") })

    for (w in listOf("auth", "mail")) workers["coco-$w"] = made(w, 2)
    workers["coco-ai"] = made("ai", 1)
    uploads.clear()
    assertEquals(true, setup().isOutdated("mail"))
    // Coco Birthday doesn't bring Coco AI, and leaves it alone.
    workers["coco-birthday"] = made("birthday", 2)
    assertEquals(false, setup(ai = false).isOutdated("birthday"))
    setup().setUp("mail")
    assertEquals(setOf("coco-ai"), uploads.keys)
  }

  @Test fun aiAsksWhoWasChosen_andAnOldKeyDoesntStay() = runTest {
    for (w in listOf("auth", "mail", "ai")) workers["coco-$w"] = made(w, 2)
    setup().setAi("mail", AiPart.Text, AiChoice.Own("https://ai.example/v1", "m"), "secret") {}
    val own = cloudflare.settings.getValue("coco-ai")
    assertTrue(own, own.contains("""{"type":"inherit","name":"COCO_BUNDLE"}""") && own.contains("""{"type":"secret_text","name":"AI_KEY","text":"secret"}"""))

    workers["coco-ai"] = made("ai", 2).dropLast(1) + """,{"type":"plain_text","name":"AI_URL","text":"https://ai.example/v1"},{"type":"plain_text","name":"AI_MODEL","text":"m"},{"type":"secret_text","name":"AI_KEY"}]"""
    assertEquals(AiSetting(AiChoice.Own("https://ai.example/v1", "m")), setup().ai())
    setup().setAi("mail", AiPart.Text, AiChoice.Off, null) {}
    val off = cloudflare.settings.getValue("coco-ai")
    assertTrue(off, off.contains(""""name":"AI_URL","text":"off"""") && !off.contains("AI_KEY"))
    setup().setAi("mail", AiPart.Text, AiChoice.Cloudflare, null) {}
    val cloud = cloudflare.settings.getValue("coco-ai")
    assertTrue(cloud, cloud.contains(""""name":"AI_URL","text":"cloudflare"""") && !cloud.contains("AI_KEY"))
  }

  @Test fun aKeyPutOnTheServerByHand_isSaid_andStaysToGoBackTo() = runTest {
    for (w in listOf("auth", "push")) workers["coco-$w"] = made(w, 2)
    fun ai(url: String) = made("ai", 2).dropLast(1) + """,{"type":"secret_text","name":"OPENCODE_API_KEY"}$url]"""
    workers["coco-ai"] = ai("")
    assertEquals(AiSetting(AiChoice.ByHand, byHand = true), setup().ai())
    // Coco Cloud sets it, whose own server calls no AI.
    setup().setAi("push", AiPart.Text, AiChoice.Cloudflare, null) {}
    assertTrue("""{"type":"inherit","name":"OPENCODE_API_KEY"}""" in cloudflare.settings.getValue("coco-ai"))
    workers["coco-ai"] = ai(""",{"type":"plain_text","name":"AI_URL","text":"cloudflare"}""")
    assertEquals(AiSetting(AiChoice.Cloudflare, byHand = true), setup().ai())
    setup().setAi("push", AiPart.Text, AiChoice.ByHand, null) {}
    assertFalse("AI_URL" in cloudflare.settings.getValue("coco-ai"))
  }

  @Test fun voiceGoesWithText_untilItIsChosenByItself() = runTest {
    for (w in listOf("auth", "push")) workers["coco-$w"] = made(w, 2)
    fun ai(vararg vars: Pair<String, String?>) {
      workers["coco-ai"] = made("ai", 2).dropLast(1) + vars.joinToString("") { (name, value) -> if (value == null) """,{"type":"secret_text","name":"$name"}""" else """,{"type":"plain_text","name":"$name","text":"$value"}""" } + "]"
    }
    ai()
    setup().setAi("push", AiPart.Text, AiChoice.ChatGpt, "login") {}
    val chatGpt = cloudflare.settings.getValue("coco-ai")
    assertTrue(chatGpt, chatGpt.contains(""""name":"AI_URL","text":"chatgpt"""") && chatGpt.contains("""{"type":"secret_text","name":"CHATGPT_LOGIN","text":"login"}""") && "VOICE" !in chatGpt)

    ai("AI_URL" to "chatgpt", "CHATGPT_LOGIN" to null)
    assertEquals(AiSetting(AiChoice.ChatGpt, chatGpt = true), setup().ai())
    assertEquals(AiChoice.ChatGpt, setup().ai().voice)
    // Text goes elsewhere; voice, which went with it, too, and nobody needs the login any more.
    setup().setAi("push", AiPart.Text, AiChoice.Cloudflare, null) {}
    assertFalse("CHATGPT_LOGIN" in cloudflare.settings.getValue("coco-ai"))

    ai("AI_URL" to "chatgpt", "VOICE_URL" to "chatgpt", "CHATGPT_LOGIN" to null)
    setup().setAi("push", AiPart.Text, AiChoice.Own("https://ai.example/v1", "m"), "") {}
    val both = cloudflare.settings.getValue("coco-ai")
    assertTrue(both, listOf("CHATGPT_LOGIN", "VOICE_URL").all { """{"type":"inherit","name":"$it"}""" in both } && "AI_KEY" !in both)

    ai("AI_URL" to "https://ai.example/v1", "AI_MODEL" to "m", "AI_KEY" to null)
    assertEquals(AiChoice.Off, setup().ai().voice)
    setup().setAi("push", AiPart.Voice, AiChoice.Own("https://voice.example/v1", "whisper-1"), "v") {}
    val voice = cloudflare.settings.getValue("coco-ai")
    assertTrue(voice, """{"type":"inherit","name":"AI_KEY"}""" in voice && """"name":"VOICE_KEY","text":"v"""" in voice)
    // Another model at the same address: the key stays.
    setup().setAi("push", AiPart.Text, AiChoice.Own("https://ai.example/v1", "other"), null) {}
    assertTrue("""{"type":"inherit","name":"AI_KEY"}""" in cloudflare.settings.getValue("coco-ai"))
  }

  @Test fun theLanguageModelDecides_whenItIsChosen_andThereIsOne() = runTest {
    for (w in listOf("auth", "push")) workers["coco-$w"] = made(w, 2)
    workers["coco-ai"] = made("ai", 2)
    assertEquals(AiChoice.Cloudflare, setup().ai().decide)
    setup().setAi("push", AiPart.Decide, AiChoice.Llm, null) {}
    assertTrue(""""name":"DECIDE_URL","text":"llm"""" in cloudflare.settings.getValue("coco-ai"))
    workers["coco-ai"] = made("ai", 2).dropLast(1) + """,{"type":"plain_text","name":"DECIDE_URL","text":"llm"}]"""
    assertEquals(AiChoice.Llm, setup().ai().decide)
    assertEquals(AiChoice.Off, setup().ai().with(AiPart.Text, AiChoice.Off).decide)
  }

  @Test fun searchGoesWithChatGpt_orHasAKeyOfItsOwn() = runTest {
    for (w in listOf("auth", "push")) workers["coco-$w"] = made(w, 2)
    fun ai(vararg vars: Pair<String, String?>) {
      workers["coco-ai"] = made("ai", 2).dropLast(1) + vars.joinToString("") { (name, value) -> if (value == null) """,{"type":"secret_text","name":"$name"}""" else """,{"type":"plain_text","name":"$name","text":"$value"}""" } + "]"
    }
    ai("AI_URL" to "chatgpt", "CHATGPT_LOGIN" to null)
    assertEquals(AiChoice.ChatGpt, setup().ai().search)
    setup().setAi("push", AiPart.Search, AiChoice.Exa, "k") {}
    val exa = cloudflare.settings.getValue("coco-ai")
    assertTrue(exa, """"name":"SEARCH_URL","text":"exa"""" in exa && """{"type":"secret_text","name":"SEARCH_KEY","text":"k"}""" in exa && """{"type":"inherit","name":"CHATGPT_LOGIN"}""" in exa)

    ai("AI_URL" to "cloudflare", "SEARCH_URL" to "tinyfish", "SEARCH_KEY" to null)
    assertEquals(AiSetting(AiChoice.Cloudflare, ownSearch = AiChoice.TinyFish), setup().ai())
    // Text is chosen anew: the search and its key stay.
    setup().setAi("push", AiPart.Text, AiChoice.Off, null) {}
    val text = cloudflare.settings.getValue("coco-ai")
    assertTrue(text, listOf("SEARCH_URL", "SEARCH_KEY").all { """{"type":"inherit","name":"$it"}""" in text })
    setup().setAi("push", AiPart.Search, AiChoice.Off, null) {}
    assertFalse("SEARCH_KEY" in cloudflare.settings.getValue("coco-ai"))
    ai("AI_URL" to "cloudflare")
    assertEquals(AiChoice.Off, setup().ai().search)
  }

  @Test fun filesAreOnlyThereForThoseWhoWantThem_andStay() = runTest {
    cloudflare.buckets = null
    setup().setUp("jobs")
    assertFalse("FILES" in uploads.getValue("coco-jobs"))
    assertEquals(emptyList<String>(), cloudflare.askedR2)
    assertEquals(null, setup().keepsFiles("birthday"))

    for (w in listOf("auth", "jobs")) workers["coco-$w"] = made(w, 2)
    assertEquals(false, setup().keepsFiles("jobs"))
    try {
      setup().keepFiles("jobs") {}
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, "asks for a card" in e.message!!)
    }
    assertFalse("coco-jobs" in cloudflare.settings)
    cloudflare.buckets = mutableSetOf()
    setup().keepFiles("jobs") {}
    assertEquals(setOf("coco-jobs"), cloudflare.buckets)
    val on = cloudflare.settings.getValue("coco-jobs")
    assertTrue(on, """{"type":"inherit","name":"COCO_BUNDLE"}""" in on && """{"type":"r2_bucket","name":"FILES","bucket_name":"coco-jobs"}""" in on)
  }

  @Test fun filesOfAServerSetUpByHand_areKept_byAnAppWithoutARightToThem() = runTest {
    for (w in listOf("auth", "jobs")) workers["coco-$w"] = """[{"type":"d1","name":"DB","id":"db"}]"""
    workers["coco-jobs"] = """[{"type":"d1","name":"DB","id":"db"},{"type":"r2_bucket","name":"FILES","bucket_name":"coco-jobs"}]"""
    cloudflare.migrated = listOf("1.sql")
    cloudflare.buckets = null
    setup(takeOver = true).setUp("jobs")
    assertTrue(uploads.getValue("coco-jobs"), """{"type":"inherit","name":"FILES"}""" in uploads.getValue("coco-jobs"))
    assertEquals(emptyList<String>(), cloudflare.askedR2)
    assertEquals(true, setup().keepsFiles("jobs"))
    workers["coco-jobs"] = """[{"type":"r2_bucket","name":"FILES","bucket_name":"another"}]"""
    uploads.clear(); changes.clear()
    refused("another bucket", setup(takeOver = true), "jobs")
  }

  @Test fun aRefusedUpdatePutsTheDatabaseBack() = runTest {
    workers["coco-auth"] = made("auth", 1)
    workers["coco-birthday"] = made("birthday", 2)
    cloudflare.refuseUpload = true
    try {
      setup().setUp("birthday")
      fail()
    } catch (e: CloudflareException) {
      assertEquals(10021, e.code)
    }
    assertEquals("POST d1/database/db/time_travel/restore", changes.last())
  }
}

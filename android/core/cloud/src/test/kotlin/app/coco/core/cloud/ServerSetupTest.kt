package app.coco.core.cloud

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

  private fun setup(version: Long = 2) = ServerSetup(CloudflareApi({ "token" }, cloudflare.engine), "acc", cloudflare.files(version)) { true }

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
    assertEquals(null, setup().ai())
    setup().setAi("mail", AiChoice.Cloudflare, "") {}
    assertTrue(uploads.getValue("coco-ai").contains(""""type":"ai","name":"AI""""))
    assertTrue(changes.any { it.endsWith("coco-mail/subdomain") })
    assertFalse(changes.any { it.endsWith("coco-ai/subdomain") })

    for (w in listOf("auth", "mail")) workers["coco-$w"] = made(w, 2)
    workers["coco-ai"] = made("ai", 1)
    uploads.clear()
    assertEquals(true, setup().isOutdated("mail"))
    // Coco Birthday doesn't bring Coco AI, and leaves it alone.
    workers["coco-birthday"] = made("birthday", 2)
    assertEquals(false, setup().isOutdated("birthday"))
    setup().setUp("mail")
    assertEquals(setOf("coco-ai"), uploads.keys)
  }

  @Test fun aiAsksWhoWasChosen_andAnOldKeyDoesntStay() = runTest {
    for (w in listOf("auth", "mail", "ai")) workers["coco-$w"] = made(w, 2)
    setup().setAi("mail", AiChoice.Own("https://ai.example/v1", "m"), "secret") {}
    val own = cloudflare.settings.getValue("coco-ai")
    assertTrue(own, own.contains("""{"type":"inherit","name":"COCO_BUNDLE"}""") && own.contains("""{"type":"secret_text","name":"AI_KEY","text":"secret"}"""))

    workers["coco-ai"] = made("ai", 2).dropLast(1) + """,{"type":"plain_text","name":"AI_URL","text":"https://ai.example/v1"},{"type":"plain_text","name":"AI_MODEL","text":"m"},{"type":"secret_text","name":"AI_KEY"}]"""
    assertEquals(AiChoice.Own("https://ai.example/v1", "m"), setup().ai())
    setup().setAi("mail", AiChoice.Off, "") {}
    val off = cloudflare.settings.getValue("coco-ai")
    assertTrue(off, off.contains(""""name":"AI_URL","text":"off"""") && !off.contains("AI_KEY"))
    setup().setAi("mail", AiChoice.Cloudflare, "") {}
    assertFalse(cloudflare.settings.getValue("coco-ai").contains("AI_"))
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

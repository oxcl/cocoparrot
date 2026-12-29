package app.coco.cloud.server

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ServerSetupTest {
  private val cloudflare = FakeCloudflare()
  private var answer: () -> Answer = { Answer.Version(2) }
  private val setup = ServerSetup(CloudflareApi({ "token" }, cloudflare.engine), "acc") { answer() }

  private suspend fun refused(says: String, version: Long = 2) {
    try {
      setup.install(MadeUpRelease.bundle(version))
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, says in e.message!!)
    }
  }

  @Test fun aNewServer_hasEverything_andIsSignedInTo() = runTest {
    assertNull(setup.find())
    var tries = 0
    answer = { if (tries++ < 2) throw IOException("no such host") else Answer.Version(2) }
    val there = setup.install(MadeUpRelease.bundle())
    assertEquals("https://coco.me.workers.dev/auth", there.addressOf("auth"))
    val upload = cloudflare.upload
    for (part in listOf(
      """"name":"ADDRESS","text":"https://coco.me.workers.dev"""", """"name":"VERSION","text":"2"""", """"name":"INSTALLED_BY","text":"app"""", """"name":"DB","id":"id-of-coco"""",
      """"new_sqlite_classes":["Runner"]""", """"jwt":"done"""", """"invocation_logs":false""", """"run_worker_first":true""", """{"type":"ai","name":"AI"}""",
    ) + listOf("AUTH_SIGNING_KEYS", "PASSWORD_PEPPER", "SEALING_KEY", "SETTINGS_KEY", "TOKEN_ENC_KEY", "SESSION_SECRET").map { """{"type":"secret_text","name":"$it","text":"""" }) assertTrue(part, part in upload)
    // Files take a card, so they wait until they are asked for.
    assertFalse("r2_bucket" in upload || "keep_bindings" in upload)
    assertEquals(2, cloudflare.queries.count { "INSERT INTO d1_migrations" in it })
    assertTrue(cloudflare.changes.containsAll(listOf("PUT workers/scripts/coco/schedules", "POST workers/scripts/coco/subdomain")))

    val session = setup.signIn(there, "cloud", "Pixel")
    assertTrue(session.refreshToken, Regex("crt_[\\w-]{22}\\.[\\w-]{43}").matches(session.refreshToken))
    assertFalse(session.hasPassword)
    val insert = cloudflare.queries.single { "INSERT INTO auth_sessions" in it }
    assertTrue(insert, """"cloud","Pixel"""" in insert)
    assertFalse("the server keeps only the hash", session.refreshToken.substringAfter('.') in insert)
  }

  @Test fun aServerPutThereByHand_goesOnWithAllItHas() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    cloudflare.migrated = listOf("1.sql")
    cloudflare.hasPassword = true
    cloudflare.tag = "v1"
    val there = setup.find()!!
    assertEquals(listOf("https://auth.me.example", "https://push.me.example", "https://coco.me.example/jobs"), listOf("auth", "push", "jobs").map(there::addressOf))
    assertTrue(setup.signIn(there, "cloud", "Pixel").hasPassword)
    assertEquals(emptyList<String>(), cloudflare.changes)

    setup.install(MadeUpRelease.bundle())
    val upload = cloudflare.upload
    for (part in listOf(""""keep_bindings":["secret_text","plain_text"]""", """"name":"DB","id":"mine"""", """"name":"VERSION","text":"2"""") + listOf("JOBS_FILES", "EMAIL", "SENT").map { """{"type":"inherit","name":"$it"}""" }) assertTrue(part, part in upload)
    // Its address and secrets stay, and only those it hasn't are made up.
    for (part in listOf(""""name":"ADDRESS"""", """"name":"HOSTS"""", """"name":"PASSWORD_PEPPER"""", """"name":"GOOGLE_CLIENT_SECRET"""", "new_sqlite_classes")) assertFalse(part, part in upload)
    assertTrue(""""name":"SETTINGS_KEY","text":"""" in upload)
    assertEquals(1, cloudflare.queries.count { "INSERT INTO d1_migrations" in it })
    assertFalse(cloudflare.changes.toString(), cloudflare.changes.any { it.endsWith("/subdomain") || it == "POST d1/database" || it.startsWith("POST r2") })
  }

  @Test fun anOlderVersion_isNeverPutOnIt() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    refused("Your server is newer", version = 0)
    cloudflare.migrated = listOf("1.sql", "2.sql", "3.sql")
    refused("database is newer")
    assertEquals(emptyList<String>(), cloudflare.changes)
  }

  @Test fun anotherWorkerOfThatName_isLeftAlone() = runTest {
    cloudflare.bindings = """[{"type":"plain_text","name":"X","text":"y"}]"""
    refused("isn't Coco's server")
    assertEquals(emptyList<String>(), cloudflare.changes)
  }

  @Test fun aRefusedUpdate_putsTheDatabaseBack() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    cloudflare.refuseUpload = true
    try {
      setup.install(MadeUpRelease.bundle())
      fail()
    } catch (e: CloudflareException) {
      assertEquals(10021, e.code)
    }
    assertEquals("POST d1/database/mine/time_travel/restore", cloudflare.changes.last())
    cloudflare.changes.clear()
    cloudflare.losesFiles = true
    refused("didn't take the website's files")
    assertEquals("POST d1/database/mine/time_travel/restore", cloudflare.changes.last())
  }

  @Test fun aVersionThatDoesntWork_givesWayToTheOneBefore() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    answer = { Answer.Failed(500) }
    refused("the one before is back")
    assertEquals(listOf("POST workers/scripts/coco/deployments", "POST d1/database/mine/time_travel/restore"), cloudflare.changes.takeLast(2))
  }

  @Test fun oneThatCantBeReached_isLeftAsItIs() = runTest {
    cloudflare.bindings = FakeCloudflare.BY_HAND
    answer = { throw IOException("offline") }
    refused("doesn't answer yet")
    assertFalse(cloudflare.changes.any { it.endsWith("/restore") || it.endsWith("/deployments") })
  }

  @Test fun files_waitForACard_andKeepTheirPlace() = runTest {
    val buckets = MadeUpRelease.bundle().manifest.buckets
    cloudflare.bindings = """[{"type":"plain_text","name":"ADDRESS","text":"https://a.example"},{"type":"d1","name":"DB","id":"db"}]"""
    cloudflare.buckets = null
    try {
      setup.addFiles(buckets)
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, "asks for a card" in e.message!!)
    }
    assertEquals("", cloudflare.settings)
    cloudflare.buckets = mutableSetOf()
    setup.addFiles(buckets)
    assertEquals(setOf("coco-jobs", "coco-mail-images"), cloudflare.buckets)
    assertTrue(cloudflare.settings, """{"type":"inherit","name":"DB"}""" in cloudflare.settings && """{"type":"r2_bucket","name":"JOBS_FILES","bucket_name":"coco-jobs"}""" in cloudflare.settings)

    cloudflare.bindings = FakeCloudflare.BY_HAND
    setup.removeFiles()
    assertTrue(cloudflare.settings, """{"type":"plain_text","name":"JOBS_FILES_NAME","text":"my-files"}""" in cloudflare.settings && """"name":"JOBS_FILES"}""" !in cloudflare.settings && """{"type":"inherit","name":"SENT"}""" in cloudflare.settings)
    cloudflare.bindings = """[{"type":"plain_text","name":"JOBS_FILES_NAME","text":"my-files"}]"""
    setup.addFiles(buckets)
    assertTrue(cloudflare.settings, """"bucket_name":"my-files"""" in cloudflare.settings && "JOBS_FILES_NAME" !in cloudflare.settings)
  }
}

package app.coco.cloud.server

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.security.KeyPairGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ServerBundleTest {
  private fun refused(release: ByteArray, from: java.security.PublicKey = MadeUpRelease.keys.public) {
    try {
      ServerBundle.open(release, from)
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, "isn't a server from the makers" in e.message!!)
    }
  }

  @Test fun aSignedRelease_isOpened_withEveryFileInItsPlace() {
    val bundle = MadeUpRelease.bundle(7)
    assertEquals(7L, bundle.manifest.version)
    assertEquals(listOf("code", "CREATE TABLE a (b);", "CREATE TABLE c (d);", "<html>"), (0..3).map { bundle.read(it).decodeToString() })
  }

  @Test fun whatSomeoneElseSigned_orChanged_isRefused() {
    val good = MadeUpRelease.of(7)
    refused(MadeUpRelease.of(7, by = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()))
    for (at in listOf(3, 10, good.size / 2, good.size - 1)) refused(good.copyOf().also { it[at] = (it[at] + 1).toByte() })
    refused(good.copyOf(good.size - 5))
    refused(ByteArray(0))
    refused("<html>Not found</html>".encodeToByteArray())
    refused(byteArrayOf(0x7f, -1, -1, -1) + good)
    // No signature at all.
    refused(ByteArray(4) + good.drop(260))
  }

  /** The app trusts the key of Coco's releases, and no other. */
  @Test fun theAppItself_refusesTheMadeUpKey() = runTest {
    val releases = ServerReleases.onGitHub(MockEngine { req -> if (req.url.encodedPath.endsWith("/server/coco-server.version")) respond("7\n") else respond(MadeUpRelease.of(7)) })
    assertEquals(7L, releases.newest())
    try {
      releases.download()
      fail()
    } catch (e: SetupException) {
      assertTrue(e.message, "isn't a server from the makers" in e.message!!)
    }
  }
}

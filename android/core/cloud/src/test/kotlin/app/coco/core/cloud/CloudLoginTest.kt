package app.coco.core.cloud

import app.coco.core.auth.SealedStore
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudLoginTest {
  private object Open : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private val store = SealedStore(MemoryKeyValueStore(), Open)
  private val page = FakeLogin()

  @Test fun itAsksForWhatIsNeeded_withoutASecret_andComesBack() = runTest {
    val login = page.login(store)
    login.signIn(page)
    val asked = page.asked.single()
    assertEquals("dash.cloudflare.com/oauth2/auth", asked.host + asked.encodedPath)
    assertEquals("account-settings.read workers-scripts.edit d1.write offline_access", asked.parameters["scope"])
    assertEquals("S256", asked.parameters["code_challenge_method"])
    assertFalse(asked.parameters.contains("client_secret"))
    assertTrue(asked.parameters["state"]!!.startsWith("com.cocoparrot.test."))
    assertEquals("good", login.token())
    assertTrue("workers-r2.write" in CloudLogin.scopes(files = true))
  }

  @Test fun itRenewsItself_onceForAllWhoAsk_andAfterARestart() = runTest {
    page.login(store).signIn(page)
    page.now += 3_600_000
    page.access = "second"
    val again = page.login(store)
    // What renews it works one time: two at once must not both use it.
    assertEquals(listOf("second", "second"), listOf(async { again.token() }, async { again.token() }).awaitAll())
    page.now += 3_600_000
    page.access = "third"
    assertEquals("third", page.login(store).token())
  }

  @Test fun takenBack_itSaysSo_andSignedOutCloudflareForgetsIt() = runTest {
    val login = page.login(store)
    login.signIn(page)
    login.signOut()
    assertEquals(listOf("r1"), page.revoked)
    assertFalse(login.isIn)
    login.signIn(page)
    page.now += 3_600_000
    page.takenBack = true
    try {
      login.token()
      fail()
    } catch (_: SignInAgainException) {
    }
    assertFalse(page.login(store).isIn)
  }

  @Test fun oneSignIn_isEnoughForAllApps_butWhatRenewsItStays() = runTest {
    val birthday = page.login(store)
    val pills = page.login(SealedStore(MemoryKeyValueStore(), Open), others = birthday::own)
    assertFalse(pills.othersAreIn())
    birthday.signIn(page)
    assertTrue(pills.othersAreIn())
    page.now += 3_600_000
    page.access = "second"
    assertEquals("second", pills.token())
    assertFalse(pills.isIn)
    // Signing out of the app that only borrows takes nothing from the other.
    pills.signOut()
    assertEquals(emptyList<String>(), page.revoked)
    assertEquals("second", birthday.token())
    birthday.signOut()
    assertTrue(runCatching { pills.token() }.exceptionOrNull() is SignInAgainException)
  }

  @Test fun anAppThatKeepsFiles_needsASignInThatCoversThem() = runTest {
    val birthday = page.login(store)
    birthday.signIn(page)
    val jobs = page.login(SealedStore(MemoryKeyValueStore(), Open), files = true, others = birthday::own)
    assertFalse(jobs.othersAreIn())
    jobs.signIn(page)
    assertTrue("workers-r2.write" in page.asked.last().parameters["scope"]!!)
    assertEquals("good", jobs.own(files = true))
    assertEquals(null, birthday.own(files = true))
  }
}

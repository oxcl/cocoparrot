package app.coco.cloud.cloudflare

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import app.coco.cloud.server.CloudflareAccount
import app.coco.cloud.server.NotSignedInException
import app.coco.cloud.server.SetupException
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.SealedStore
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.TokenCipher
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.Connection
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.common.MemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSigningInfo

/** Robolectric's package manager doesn't compare signing keys. */
@Implements(className = "android.app.ApplicationPackageManager")
class ShadowSigners : ShadowApplicationPackageManager() {
  @Implementation fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int) = packageName == "ours" || packageName == "com.cocoparrot.cloud"
}

/** What the other apps get, and when. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowSigners::class])
class CloudProviderTest {
  private object Open : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val kv = MemoryKeyValueStore()
  private val page = FakeLogin()
  /** The server: whether it is there, what comes of setting it up, and what it answers for an app. */
  private var isThere = false
  private val working = MutableStateFlow(false)
  private var fails: Exception? = null
  private val account = CocoAccount(SecureTokenStore(MemoryKeyValueStore(), Open), "cloud", "Pixel", engine = MockEngine { respond("{}") })
  private var live: (String?) -> LiveAccess = { LiveAccess("access after $it", "acc", 5) }
  private var accounts = listOf(CloudflareAccount("acc", "Mine"))

  private fun cloudflare(scope: CoroutineScope) = SealedStore(kv, Open).let { Cloudflare(page.login(it), it, scope, { accounts }) { working.first { !it }; isThere = fails == null; isThere } }

  /** Cloudflare's answers come from other threads. */
  private suspend fun Cloudflare.signsIn() {
    signIn(page)
    state.first { !it.signingIn }
  }

  private suspend fun Cloudflare.asks(method: String, caller: String? = "ours") = CloudProvider.answer(context, caller, method, "birthday", this@CloudProviderTest.account, live = { live(it) }) {
    this to { app -> fails?.let { throw it }; Connection("https://a.test", "https://$app.test", "once", CloudAccess("Mine")).takeIf { isThere } }
  }

  @Before fun signed() {
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    shadowOf(context.packageManager).installPackage(own)
    for (name in listOf("ours", "stranger")) shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name })
  }

  @Test fun withAServer_anAppIsSignedInAtOnce() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    assertNull(cloudApp.asks(CocoCloud.CONNECT))
    assertNull("nobody was asked", cloudApp.state.value.asking)
    assertNull(cloudApp.asks(CocoCloud.NAME))
    assertEquals(false, cloudApp.asks(CocoCloud.RECEIVES)?.getBoolean(CocoCloud.RECEIVES))
    cloudApp.signsIn()
    runCurrent()
    assertEquals("Mine", cloudApp.asks(CocoCloud.NAME)?.getString(CocoCloud.NAME))
    for (method in listOf(CocoCloud.ASK, CocoCloud.CONNECT)) assertTrue("https://birthday.test" in cloudApp.asks(method)!!.getString(CocoCloud.CONNECT)!!)
    assertNull(cloudApp.state.value.asking)
  }

  @Test fun strangers_getNothing_andAskNothing() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    cloudApp.signsIn()
    for (caller in listOf("stranger", null)) for (method in listOf(CocoCloud.ASK, CocoCloud.CONNECT, CocoCloud.NAME, CocoCloud.RECEIVES, CocoCloud.LIVE)) assertNull(cloudApp.asks(method, caller))
    assertNull(cloudApp.state.value.asking)
  }

  @Test fun theAppThatTalks_getsTheLiveModel_orWhyThereIsNone() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    assertEquals("""{"access":"access after birthday","account":"acc","until":5}""", cloudApp.asks(CocoCloud.LIVE)?.getString(CocoCloud.LIVE))
    live = { throw NoLiveModelException("It is off.") }
    assertEquals("It is off.", cloudApp.asks(CocoCloud.LIVE)?.getString(CocoCloud.NOBODY))
    live = { throw NoLiveModelException(null) }
    assertNull(cloudApp.asks(CocoCloud.LIVE))
    live = { throw java.io.IOException("offline") }
    assertTrue(cloudApp.asks(CocoCloud.LIVE)!!.getBoolean(CocoCloud.OFFLINE))
  }

  @Test fun askedByAnApp_signingInSetsUpTheServer_andTheAppGoesOn() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { cloudApp.goesOn.collect { fronts += it } }
    assertNull(cloudApp.asks(CocoCloud.ASK))
    assertEquals("ours", cloudApp.state.value.asking)
    accounts += CloudflareAccount("work", "Work")
    cloudApp.signsIn()
    assertEquals(2, cloudApp.state.value.choices.size)
    working.value = true
    cloudApp.use(accounts.last())
    runCurrent()
    assertEquals(emptyList<String>(), fronts)
    working.value = false
    runCurrent()
    assertEquals(listOf("ours"), fronts)
    assertNull(cloudApp.state.value.asking)
  }

  @Test fun whenItCantBeSetUp_theAppIsntSentOn_andWhyIsSaid() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { cloudApp.goesOn.collect { fronts += it } }
    cloudApp.ask("ours")
    fails = SetupException("Your server is too old for this.")
    cloudApp.signsIn()
    runCurrent()
    assertEquals(emptyList<String>(), fronts)
    assertEquals("ours", cloudApp.state.value.asking)
    assertEquals("Your server is too old for this.", cloudApp.asks(CocoCloud.CONNECT)?.getString(CocoCloud.ERROR))
    fails = java.io.IOException("offline")
    assertTrue(cloudApp.asks(CocoCloud.CONNECT)!!.getBoolean(CocoCloud.OFFLINE))
  }

  @Test fun noConnection_isNotTheEndOfTheSignIn() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    cloudApp.signsIn()
    page.now += 3_600_000
    page.offline = true
    assertTrue(runCatching { cloudApp.token() }.exceptionOrNull() is java.io.IOException)
    assertEquals("Mine", cloudApp.state.value.account?.name)
    page.offline = false
    page.takenBack = true
    assertTrue(runCatching { cloudApp.token() }.exceptionOrNull() is NotSignedInException)
    assertTrue(cloudApp.state.value.ended)
    page.takenBack = false
    cloudApp.signsIn()
    assertNull(cloudApp.state.value.error)
    assertEquals("good", cloudApp.token())
    cloudApp.signOut()
    assertNull(cloudApp.state.value.account)
    assertEquals(1, page.revoked.size)
  }

  @Test fun turnedDownInTheBrowser_itSaysSo() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    page.refuses = true
    cloudApp.signsIn()
    assertTrue("You didn't let the app in" in cloudApp.state.value.error!!)
    assertNull(cloudApp.state.value.account)
  }
}

package app.coco.cloud.cloudflare

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import app.coco.core.auth.SealedStore
import app.coco.core.auth.TokenCipher
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.AiSetting
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CloudState
import app.coco.core.cloud.CloudflareAccount
import app.coco.core.cloud.CocoCloud
import app.coco.core.common.MemoryKeyValueStore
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

/** Who gets what of the one sign-in. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowSigners::class])
class CloudProviderTest {
  private object Open : TokenCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
  }

  private class Own : OwnServer {
    override val state = MutableStateFlow(CloudState())
    val connected = mutableListOf<CloudAccess>()
    var ai = AiSetting(AiChoice.Cloudflare)
    override fun connect(to: CloudAccess) { connected += to; state.value = CloudState(access = to, ai = ai) }
  }

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val kv = MemoryKeyValueStore()
  private val page = FakeLogin()
  private val own = Own()
  private var accounts = listOf(CloudflareAccount("acc", "Mine"))

  private fun cloudflare(scope: CoroutineScope) = SealedStore(kv, Open).let { Cloudflare(page.login(it), it, scope, { accounts }, own) }

  /** Cloudflare's answers come from other threads. */
  private suspend fun Cloudflare.signsIn(forApp: String? = null) {
    signIn(page, forApp)
    state.first { !it.signingIn }
  }

  private var receives = false
  private suspend fun Cloudflare.asks(method: String, caller: String? = "ours") = CloudProvider.answer(context, caller, method, { receives }) { this }

  @Before fun signed() {
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    shadowOf(context.packageManager).installPackage(own)
    for (name in listOf("ours", "stranger")) shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name })
  }

  @Test fun signedIn_anAppGetsInByItself_untilItIsTakenBack_andByATapAgain() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    assertNull(cloudApp.asks(CocoCloud.TOKEN))
    assertEquals("no server yet", false, cloudApp.asks(CocoCloud.RECEIVES)?.getBoolean(CocoCloud.RECEIVES))
    receives = true
    assertEquals(true, cloudApp.asks(CocoCloud.RECEIVES)?.getBoolean(CocoCloud.RECEIVES))
    assertNull(cloudApp.asks(CocoCloud.RECEIVES, caller = "stranger"))
    assertNull(cloudApp.asks(CocoCloud.NAME))
    cloudApp.signsIn()
    assertEquals("Mine", cloudApp.asks(CocoCloud.NAME)?.getString(CocoCloud.NAME))
    assertEquals("only told", emptySet<String>(), cloudApp.state.value.apps)
    assertEquals("Mine", cloudApp.state.value.account?.name)
    assertEquals(listOf("acc"), own.connected.map { it.accountId })
    assertTrue("Mine" in cloudApp.asks(CocoCloud.ASK)!!.getString(CocoCloud.ACCESS)!!)
    assertNull(cloudApp.state.value.asking)
    assertEquals("good", cloudApp.asks(CocoCloud.TOKEN)?.getString(CocoCloud.TOKEN))
    assertEquals(setOf("ours"), cloudApp.state.value.apps)
    cloudApp.takeBack("ours")
    // Also after a restart.
    for (one in listOf(cloudApp, cloudflare(backgroundScope))) {
      assertNull(one.asks(CocoCloud.TOKEN))
      assertNull(one.asks(CocoCloud.ACCESS))
    }
    assertTrue(cloudApp.asks(CocoCloud.ASK) != null)
    assertEquals("good", cloudApp.asks(CocoCloud.TOKEN)?.getString(CocoCloud.TOKEN))
  }

  @Test fun askedWhileCocoSetsUpItsOwn_theAppGoesOnAfterwards() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { cloudApp.goesOn.collect { fronts += it } }
    cloudApp.signsIn()
    own.state.value = CloudState(step = "Creating")
    assertNull(cloudApp.asks(CocoCloud.ASK))
    runCurrent()
    assertEquals("ours", cloudApp.state.value.asking)
    assertEquals(emptyList<String>(), fronts)
    own.state.value = CloudState()
    runCurrent()
    assertNull(cloudApp.state.value.asking)
    assertEquals(listOf("ours"), fronts)
  }

  @Test fun strangers_getNothing_andAskNothing() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    cloudApp.signsIn()
    for (caller in listOf("stranger", null)) for (method in listOf(CocoCloud.ASK, CocoCloud.ACCESS, CocoCloud.TOKEN, CocoCloud.NAME)) assertNull(cloudApp.asks(method, caller))
    assertNull(cloudApp.state.value.asking)
  }

  @Test fun askedByAnApp_signingInLetsItIn_afterCocosOwnServer() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { cloudApp.goesOn.collect { fronts += it } }
    cloudApp.ask("ours")
    accounts += CloudflareAccount("work", "Work")
    cloudApp.signsIn("ours")
    assertEquals(2, cloudApp.state.value.choices.size)
    cloudApp.use(accounts.last())
    runCurrent()
    assertEquals(listOf("ours"), fronts)
    assertEquals(setOf("ours"), cloudApp.state.value.apps)
    // While Coco sets up its own server no app does: both bring Coco Auth.
    own.state.value = CloudState(step = "Creating")
    assertNull(cloudApp.asks(CocoCloud.ACCESS))
  }

  @Test fun nobodyChoseAiYet_itIsAskedOnce_beforeTheAppGoesOn() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { cloudApp.goesOn.collect { fronts += it } }
    own.ai = AiSetting()
    cloudApp.signsIn("ours")
    runCurrent()
    assertTrue(cloudApp.state.value.asksAi)
    assertEquals(emptyList<String>(), fronts)
    cloudApp.aiIsAnswered()
    runCurrent()
    assertEquals(listOf("ours"), fronts)
    // Chosen on the server by now.
    own.ai = AiSetting(AiChoice.Off)
    cloudApp.signsIn()
    runCurrent()
    assertEquals(false, cloudApp.state.value.asksAi)
  }

  @Test fun signedOut_nobodyGetsIn_andNoConnectionIsNotTheSame() = runTest {
    val cloudApp = cloudflare(backgroundScope)
    cloudApp.signsIn("ours")
    page.now += 3_600_000
    page.offline = true
    assertTrue(cloudApp.asks(CocoCloud.TOKEN)!!.getBoolean(CocoCloud.OFFLINE))
    assertEquals("Mine", cloudApp.state.value.account?.name)
    page.offline = false
    page.takenBack = true
    assertNull(cloudApp.asks(CocoCloud.TOKEN))
    assertTrue(cloudApp.state.value.ended)
    page.takenBack = false
    cloudApp.signsIn()
    assertNull(cloudApp.state.value.error)
    assertEquals("good", cloudApp.asks(CocoCloud.TOKEN)?.getString(CocoCloud.TOKEN))
    cloudApp.signOut()
    assertNull(cloudApp.asks(CocoCloud.TOKEN))
    assertEquals(emptySet<String>(), cloudApp.state.value.apps)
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

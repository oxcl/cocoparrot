package app.coco.coco.cloud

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
import app.coco.core.cloud.CocoHub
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
  @Implementation fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int) = packageName == "ours" || packageName == "com.cocoparrot.coco"
}

/** Who gets what of the one sign-in. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowSigners::class])
class HubTest {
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
  private suspend fun Cloudflare.asks(method: String, caller: String? = "ours") = HubProvider.answer(context, caller, method, { receives }) { this }

  @Before fun signed() {
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    shadowOf(context.packageManager).installPackage(own)
    for (name in listOf("ours", "stranger")) shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name })
  }

  @Test fun signedIn_anAppGetsInByItself_untilItIsTakenBack_andByATapAgain() = runTest {
    val hub = cloudflare(backgroundScope)
    assertNull(hub.asks(CocoHub.TOKEN))
    assertEquals("no server yet", false, hub.asks(CocoHub.RECEIVES)?.getBoolean(CocoHub.RECEIVES))
    receives = true
    assertEquals(true, hub.asks(CocoHub.RECEIVES)?.getBoolean(CocoHub.RECEIVES))
    assertNull(hub.asks(CocoHub.RECEIVES, caller = "stranger"))
    assertNull(hub.asks(CocoHub.NAME))
    hub.signsIn()
    assertEquals("Mine", hub.asks(CocoHub.NAME)?.getString(CocoHub.NAME))
    assertEquals("only told", emptySet<String>(), hub.state.value.apps)
    assertEquals("Mine", hub.state.value.account?.name)
    assertEquals(listOf("acc"), own.connected.map { it.accountId })
    assertTrue("Mine" in hub.asks(CocoHub.ASK)!!.getString(CocoHub.ACCESS)!!)
    assertNull(hub.state.value.asking)
    assertEquals("good", hub.asks(CocoHub.TOKEN)?.getString(CocoHub.TOKEN))
    assertEquals(setOf("ours"), hub.state.value.apps)
    hub.takeBack("ours")
    // Also after a restart.
    for (one in listOf(hub, cloudflare(backgroundScope))) {
      assertNull(one.asks(CocoHub.TOKEN))
      assertNull(one.asks(CocoHub.ACCESS))
    }
    assertTrue(hub.asks(CocoHub.ASK) != null)
    assertEquals("good", hub.asks(CocoHub.TOKEN)?.getString(CocoHub.TOKEN))
  }

  @Test fun askedWhileCocoSetsUpItsOwn_theAppGoesOnAfterwards() = runTest {
    val hub = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { hub.goesOn.collect { fronts += it } }
    hub.signsIn()
    own.state.value = CloudState(step = "Creating")
    assertNull(hub.asks(CocoHub.ASK))
    runCurrent()
    assertEquals("ours", hub.state.value.asking)
    assertEquals(emptyList<String>(), fronts)
    own.state.value = CloudState()
    runCurrent()
    assertNull(hub.state.value.asking)
    assertEquals(listOf("ours"), fronts)
  }

  @Test fun strangers_getNothing_andAskNothing() = runTest {
    val hub = cloudflare(backgroundScope)
    hub.signsIn()
    for (caller in listOf("stranger", null)) for (method in listOf(CocoHub.ASK, CocoHub.ACCESS, CocoHub.TOKEN, CocoHub.NAME)) assertNull(hub.asks(method, caller))
    assertNull(hub.state.value.asking)
  }

  @Test fun askedByAnApp_signingInLetsItIn_afterCocosOwnServer() = runTest {
    val hub = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { hub.goesOn.collect { fronts += it } }
    hub.ask("ours")
    accounts += CloudflareAccount("work", "Work")
    hub.signsIn("ours")
    assertEquals(2, hub.state.value.choices.size)
    hub.use(accounts.last())
    runCurrent()
    assertEquals(listOf("ours"), fronts)
    assertEquals(setOf("ours"), hub.state.value.apps)
    // While Coco sets up its own server no app does: both bring Coco Auth.
    own.state.value = CloudState(step = "Creating")
    assertNull(hub.asks(CocoHub.ACCESS))
  }

  @Test fun nobodyChoseAiYet_itIsAskedOnce_beforeTheAppGoesOn() = runTest {
    val hub = cloudflare(backgroundScope)
    val fronts = mutableListOf<String>()
    backgroundScope.launch { hub.goesOn.collect { fronts += it } }
    own.ai = AiSetting()
    hub.signsIn("ours")
    runCurrent()
    assertTrue(hub.state.value.asksAi)
    assertEquals(emptyList<String>(), fronts)
    hub.aiIsAnswered()
    runCurrent()
    assertEquals(listOf("ours"), fronts)
    // Chosen on the server by now.
    own.ai = AiSetting(AiChoice.Off)
    hub.signsIn()
    runCurrent()
    assertEquals(false, hub.state.value.asksAi)
  }

  @Test fun signedOut_nobodyGetsIn_andNoConnectionIsNotTheSame() = runTest {
    val hub = cloudflare(backgroundScope)
    hub.signsIn("ours")
    page.now += 3_600_000
    page.offline = true
    assertTrue(hub.asks(CocoHub.TOKEN)!!.getBoolean(CocoHub.OFFLINE))
    assertEquals("Mine", hub.state.value.account?.name)
    page.offline = false
    page.takenBack = true
    assertNull(hub.asks(CocoHub.TOKEN))
    assertTrue(hub.state.value.ended)
    page.takenBack = false
    hub.signsIn()
    assertNull(hub.state.value.error)
    assertEquals("good", hub.asks(CocoHub.TOKEN)?.getString(CocoHub.TOKEN))
    hub.signOut()
    assertNull(hub.asks(CocoHub.TOKEN))
    assertEquals(emptySet<String>(), hub.state.value.apps)
    assertEquals(1, page.revoked.size)
  }

  @Test fun turnedDownInTheBrowser_itSaysSo() = runTest {
    val hub = cloudflare(backgroundScope)
    page.refuses = true
    hub.signsIn()
    assertTrue("You didn't let the app in" in hub.state.value.error!!)
    assertNull(hub.state.value.account)
  }
}

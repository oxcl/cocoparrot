package app.coco.core.auth

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSigningInfo

private const val CALENDAR = "test.calendar"

/** What the other app's [PhoneSignInProvider] answers. */
class OtherApp : ContentProvider() {
  override fun onCreate() = true
  override fun call(method: String, arg: String?, extras: Bundle?) = answer()
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

  companion object {
    var answer: () -> Bundle? = { null }
  }
}

/** Robolectric's package manager doesn't compare signing keys. */
@Implements(className = "android.app.ApplicationPackageManager")
class ShadowSigners : ShadowApplicationPackageManager() {
  @Implementation fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int) = sameKey

  companion object {
    var sameKey = true
  }
}

/** Two apps on a simulated Android, signed with the same key or not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowSigners::class])
class PhoneAppsTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val packages = shadowOf(context.packageManager)
  private val account = CocoAccount(newStore().apply { session = StoredSession("a", "r", Long.MAX_VALUE, "s1", ANN) }, "birthday", "Phone")

  private fun install() {
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    packages.installPackage(own)
    packages.installPackage(PackageInfo().apply { packageName = CALENDAR })
    val name = ComponentName(CALENDAR, OtherApp::class.java.name)
    packages.addOrUpdateProvider(ProviderInfo().apply { packageName = CALENDAR; this.name = name.className; authority = "$CALENDAR.signin" })
    packages.addIntentFilterForProvider(name, IntentFilter(PhoneApps.ACTION))
    Robolectric.buildContentProvider(OtherApp::class.java).create("$CALENDAR.signin")
  }

  private fun signedIn(username: String, authUrl: String = DEFAULT_URLS.authUrl) = Bundle().apply {
    putString(PhoneApps.USERNAME, username)
    putString(PhoneApps.AUTH_URL, authUrl)
  }

  private fun state() = runBlocking { PhoneApps(context).state(CALENDAR, account) }

  @Before fun sameKey() { ShadowSigners.sameKey = true }

  @Test fun anAppIsReady_whenItHasTheSameAccount() {
    assertEquals(PhoneAppState.MISSING, state())
    install()
    val answers = listOf(null, signedIn("ben"), signedIn("ann", "https://other.test"), signedIn("ann"))
    val states = answers.map { answer -> OtherApp.answer = { answer }; state() }
    assertEquals(listOf(PhoneAppState.NOT_SIGNED_IN, PhoneAppState.NOT_SIGNED_IN, PhoneAppState.NOT_SIGNED_IN, PhoneAppState.READY), states)
    OtherApp.answer = { error("crashed") }
    assertEquals(PhoneAppState.UNKNOWN, state())
  }

  @Test fun anAppOfSomeoneElse_isNotOurs() {
    install()
    ShadowSigners.sameKey = false
    OtherApp.answer = { signedIn("ann") }
    assertEquals(PhoneAppState.MISSING, state())
  }
}

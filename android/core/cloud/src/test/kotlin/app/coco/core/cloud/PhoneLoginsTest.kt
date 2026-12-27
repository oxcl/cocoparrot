package app.coco.core.cloud

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlinx.coroutines.runBlocking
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
  @Implementation fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int) = packageName == "ours"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowSigners::class])
class PhoneLoginsTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private var asked = 0

  private fun answer(caller: String?, own: suspend (Boolean) -> String? = { "pass" }) =
    runBlocking { PhoneLogins.answer(context, caller, files = false) { asked++; own(it) } }

  @Before fun signed() {
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    own.signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature("aa"))) }
    shadowOf(context.packageManager).installPackage(own)
    for (name in listOf("ours", "stranger")) shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name })
  }

  @Test fun onlyCocoApps_getSomething() {
    assertEquals("pass", answer("ours")?.getString(PhoneLogins.TOKEN))
    assertEquals(1, asked)
    assertNull(answer("stranger"))
    assertNull(answer(null))
    assertEquals(1, asked)
  }

  @Test fun nobodySignedIn_isNotTheSameAsNoConnection() {
    assertNull(answer("ours") { null })
    assertTrue(answer("ours") { throw IOException() }!!.getBoolean(PhoneLogins.OFFLINE))
  }
}

package app.coco.cloud.cloudflare

import android.app.Application
import android.content.Intent
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudReturnTest {
  private val app: Application = ApplicationProvider.getApplicationContext()
  private val address = "${app.packageName}://cloudflare?code=c&state=s"

  @Test fun itPassesTheAnswerOn_andLeaves() = runTest(UnconfinedTestDispatcher()) {
    val answer = async { CloudLogin.answers.first() }
    val activity = Robolectric.buildActivity(CloudReturnActivity::class.java, Intent(Intent.ACTION_VIEW, address.toUri())).create().get()
    assertEquals(address, answer.await())
    assertTrue(activity.isFinishing)
  }
}

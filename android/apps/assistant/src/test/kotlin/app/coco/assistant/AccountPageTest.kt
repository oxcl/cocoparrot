package app.coco.assistant

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.coco.assistant.chat.ChatModel
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.StoredSession
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.ui.CocoTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Coco account's row and page, with large text (1.3×) on a small screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class AccountPageTest {
  @get:Rule val rule = createComposeRule()

  /** Signed in on two devices, against an auth server in memory; nothing answers as the assistant's server. */
  @Before fun signedIn() {
    val cipher = object : TokenCipher {
      override fun encrypt(plain: ByteArray) = plain
      override fun decrypt(sealed: ByteArray) = sealed
    }
    val store = SecureTokenStore(MemoryKeyValueStore(), cipher, ServerUrls("https://auth.test", "https://localhost:1"))
    store.session = StoredSession("a", "r", Long.MAX_VALUE, "s1", AuthUser(id = 1, username = "ann", kind = "owner", apps = listOf("assistant"), mfa = true))
    val server = MockEngine {
      respond("""{"sessions":[{"id":"s1","clientName":"Pixel 9","current":true},{"id":"s2","clientName":"Old tablet"}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }
    CocoAuth::class.java.getDeclaredField("instance").apply { isAccessible = true }
      .set(CocoAuth, CocoAccount(store, "assistant", "Test phone", engine = server))
  }

  private fun there(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

  @Test fun settingsKeepsOneRow_andBackReturnsToIt() {
    val chat = ChatModel(ApplicationProvider.getApplicationContext<Application>())
    rule.setContent {
      CocoTheme(AssistantBrand) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) { MainNavigation(chat) }
      }
    }
    rule.waitUntil(5_000) { there("Couldn't load your conversations.") }
    rule.onNodeWithContentDescription("Menu").performClick()
    rule.onNodeWithText("Settings").assertIsDisplayed().performClick()
    rule.waitUntil(5_000) { there("Couldn't reach the server.") }
    listOf("Change password", "Sign out", "Signed-in devices", "Server:").forEach { assertTrue(it, !there(it)) }
    rule.onNodeWithText("Signed in as ann").performScrollTo().assertIsDisplayed().performClick()
    rule.waitUntil(5_000) { there("Old tablet") }
    listOf("Coco account", "Change password", "Sign out", "Signed-in devices", "Server: https://auth.test").forEach { assertTrue(it, there(it)) }
    rule.onNodeWithContentDescription("Back").performClick()
    rule.waitUntil(5_000) { !there("Change password") }
    // Scrolled to where it was.
    rule.onNodeWithText("Signed in as ann").assertIsDisplayed()
  }
}

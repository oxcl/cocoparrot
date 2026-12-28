package app.coco.jobs.ui

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.CocoStore
import app.coco.core.ui.CocoTheme
import app.coco.jobs.JobsBrand
import app.coco.jobs.data.Agent
import app.coco.jobs.data.Basics
import app.coco.jobs.data.Drafts
import app.coco.jobs.data.FakeServer
import app.coco.jobs.data.Language
import app.coco.jobs.data.Material
import app.coco.jobs.data.NewJobDraft
import app.coco.jobs.data.ProfileResponse
import app.coco.jobs.data.SHOP
import app.coco.jobs.data.SeenStore
import app.coco.jobs.data.ServerData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Milliseconds until something counts as not coming. Long, because a busy computer is slow; a wait ends as soon as it is there. */
const val PATIENCE = 30_000L

/** Screens on a simulated Android, with large text (1.3×) and made-up data from a server in memory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
abstract class ScreenTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()

  protected val context = ApplicationProvider.getApplicationContext<Application>()
  protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  protected val server = FakeServer().apply {
    profile = ProfileResponse(
      Basics("Alex Example", "alex@example.org", languages = listOf(Language("l1", "German", "B2"))),
      general = listOf(Material("g1", null, "Likes maps", createdAt = 1_766_000_000_000)),
    )
    details["e1"] = SHOP
    // Without one the app is a tracker (AloneOnAServerTest).
    agents = listOf(Agent("a1", "Morning searcher", listOf("search", "work"), 1_766_000_000_000, 1_766_200_000_000))
  }
  protected val data by lazy { ServerData(SeenStore(CocoStore(AndroidSqlDb(context, "screens.db", 1, CocoStore.SCHEMA))), scope) { server.api } }
  protected val repo by lazy { data.profile }
  /** Taps on notifications. */
  protected val toToday = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  protected val newJob = NewJobDraft(MemoryKeyValueStore())
  protected val drafts by lazy { Drafts(folder.root) }

  @Before fun load() = runBlocking {
    // What needs a server asks whether there is an account.
    CocoAuth.init(context, CocoAuthConfig(app = "test", appName = "Test", debug = false))
    repo.refresh()
    repo.refreshEntry("e1")
  }

  @Composable
  protected fun Screen(content: @Composable () -> Unit) = CocoTheme(JobsBrand) {
    val scope = rememberCoroutineScope()
    val undo = remember { UndoBar(SnackbarHostState(), scope, data::undo) }
    CompositionLocalProvider(
      LocalData provides data, LocalServer provides data, LocalDrafts provides drafts, LocalNewJob provides newJob, LocalUndo provides undo,
      LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f), content = content,
    )
  }

  protected fun show(content: @Composable () -> Unit) = rule.setContent { Screen(content) }

  /** The list on the screen; the tabs scroll too, sideways. */
  protected val theList = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
  protected fun scrollTo(text: String) = rule.onNode(theList).performScrollToNode(hasText(text, substring = true))

  /** None of these words means anything to somebody who has no assistant. */
  protected fun plain() {
    val texts = rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    for (word in listOf("agent", "assistant", "judge", "verdict", "priority", " run ", "Coco reads")) assertTrue("“$word” in $texts", texts.none { it.contains(word, ignoreCase = true) })
  }

  /** Taps [text] once it is there: what an answer from the server brings can come a moment later. */
  protected fun click(text: String) {
    rule.waitUntil(PATIENCE) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(text).performClick()
  }

  /** Waits until [text] is on the screen; when it never is, says what is there instead. */
  protected fun waitFor(text: String) = try {
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
  } catch (e: ComposeTimeoutException) {
    val shown = rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
    throw AssertionError("“$text” isn't there. On the screen: $shown", e)
  }
}

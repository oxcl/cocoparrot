package app.coco.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.assistant.ui.ConversationScreen
import app.coco.assistant.ui.HomeScreen
import app.coco.assistant.ui.RecordVoicePage
import app.coco.assistant.ui.SpeedTestPage
import app.coco.core.ui.close
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey
@Serializable data class Open(val id: String) : NavKey
@Serializable data object RecordVoice : NavKey
@Serializable data object TestSpeed : NavKey

@Composable
fun MainNavigation(app: AssistantApp) {
  val pages = rememberNavBackStack(Home)
  NavDisplay(
    backStack = pages,
    onBack = { pages.removeLastOrNull() },
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(app, onOpen = { pages.add(Open(it.id)) }, onRecordVoice = { pages.add(RecordVoice) }, onTestSpeed = { pages.add(TestSpeed) }) }
      entry<Open> { page ->
        val all by app.history.all.collectAsStateWithLifecycle()
        val conversation = all?.find { it.id == page.id }
        if (conversation != null) ConversationScreen(conversation, onBack = { pages.close(page) })
        else if (all != null) LaunchedEffect(Unit) { pages.close(page) }
      }
      entry<RecordVoice> { page -> RecordVoicePage(app.voice, "Back", onDone = { pages.close(page) }) }
      entry<TestSpeed> { page -> SpeedTestPage(app.speedTest, app.languages, onBack = { pages.close(page) }) }
    },
  )
}

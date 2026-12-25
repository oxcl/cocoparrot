package app.coco.assistant

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.assistant.chat.ChatModel
import app.coco.assistant.ui.ChatScreen
import app.coco.assistant.ui.SettingsScreen
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import kotlinx.serialization.Serializable

/** The conversations. */
@Serializable data object Chat : NavKey

@Serializable data object Settings : NavKey

/** The Coco account, from [Settings]. */
@Serializable data object Account : NavKey

@Composable
fun MainNavigation(chat: ChatModel) {
  val backStack = rememberNavBackStack(Chat)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Chat> { ChatScreen(chat, onSettings = { backStack.add(Settings) }) }
      entry<Settings> { SettingsScreen(onBack = back, onAccount = { backStack.add(Account) }) }
      entry<Account> { CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = { chat.clear(); CocoAuth.account.signOut() }) }
    },
  )
}

package app.coco.messenger

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.items.CocoItem
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.notify.SmsRef
import app.coco.messenger.ui.screens.ComposeScreen
import app.coco.messenger.ui.screens.ConversationView
import app.coco.messenger.ui.screens.HomeScreen
import app.coco.messenger.ui.screens.LocalConversationsScreen
import app.coco.messenger.ui.screens.NewMessageScreen
import app.coco.messenger.ui.screens.SettingsScreen
import app.coco.messenger.ui.screens.ThreadScreen

@Composable
fun MainNavigation(request: NavKey?, onRequestHandled: () -> Unit) {
  val backStack = rememberNavBackStack(Conversations)
  val context = LocalContext.current
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(registered) { if (registered) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { Cloud.followLive(context) } }
  // The selected drawer view is remembered across starts (core:ui SidebarController).
  val view by Cloud.sidebar.selected.collectAsStateWithLifecycle()

  // Deep links from notifications / other apps.
  LaunchedEffect(request) {
    if (request != null) {
      while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
      backStack.add(request)
      onRequestHandled()
    }
  }

  val back: () -> Unit = { backStack.removeLastOrNull() }
  val openHit: (CocoItem) -> Unit = { hit ->
    val r = SmsRef.of(context, hit)
    if (registered && r.lineId >= 0) backStack.add(CloudThread(r.lineId, r.addressKey, r.address))
    else if (r.threadId >= 0) backStack.add(Thread(r.threadId, r.address))
  }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Conversations> {
        if (registered) {
          HomeScreen(
            view = view,
            onSelectView = { Cloud.sidebar.select(it) },
            onOpen = { c, fromView ->
              if (fromView == "drafts") backStack.add(NewMessage(c.address, c.draft.orEmpty(), c.lineId))
              else {
                if (fromView != "trash") Cloud.markOpened(context, c)
                backStack.add(CloudThread(c.lineId, c.addressKey, c.address, trash = fromView == "trash"))
              }
            },
            onCompose = { backStack.add(NewMessage()) },
            onSettings = { backStack.add(Settings) },
            onOpenHit = openHit,
          )
        } else {
          LocalConversationsScreen(
            onOpen = { backStack.add(Thread(it.threadId, it.address)) },
            onNewMessage = { backStack.add(NewMessage()) },
            onSettings = { backStack.add(Settings) },
            onOpenHit = openHit,
          )
        }
      }
      entry<Thread> { key -> ThreadScreen(key.threadId, key.address, onBack = back, onSettings = { backStack.add(Settings) }, onSignIn = { backStack.add(SignIn) }) }
      entry<CloudThread> { key ->
        ConversationView(key.lineId, key.addressKey, key.address, onClose = back, onSettings = { backStack.add(Settings) }, trash = key.trash)
      }
      entry<NewMessage> { key ->
        if (registered) {
          ComposeScreen(
            initialAddress = key.address,
            initialBody = key.body,
            initialLine = key.lineId,
            onBack = back,
            onSent = { lineId, addressKey, address ->
              backStack.removeLastOrNull()
              backStack.add(CloudThread(lineId, addressKey, address))
            },
          )
        } else {
          NewMessageScreen(
            initialAddress = key.address,
            initialBody = key.body,
            onBack = back,
            onSent = { threadId, address ->
              backStack.removeLastOrNull()
              backStack.add(Thread(threadId, address))
            },
          )
        }
      }
      entry<Settings> { SettingsScreen(onBack = back, onSignIn = { backStack.add(SignIn) }, onAccount = { backStack.add(Account) }) }
      entry<Account> { CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = { Cloud.disconnect(context) }) }
      entry<SignIn> {
        CocoSignInScreen(
          account = CocoAuth.account,
          appName = MessengerBrand.appName,
          intro = "This phone's SMS are uploaded, and you get one inbox across every phone you're allowed to see.",
          onSignedIn = { back() },
          onBack = back,
          afterSignIn = { Cloud.connect(context) },
        )
      }
    },
  )
}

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
import app.coco.core.items.CocoItem
import app.coco.core.onboarding.AccountPage
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.SetUpPage
import app.coco.core.ui.close
import app.coco.core.ui.closeAll
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.notify.SmsRef
import app.coco.messenger.ui.KEPT_HERE
import app.coco.messenger.ui.screens.AddPhoneScreen
import app.coco.messenger.ui.screens.ComposeScreen
import app.coco.messenger.ui.screens.ConversationView
import app.coco.messenger.ui.screens.HomeScreen
import app.coco.messenger.ui.screens.ScheduledScreen
import app.coco.messenger.ui.screens.SettingsGroups
import app.coco.messenger.ui.screens.SettingsScreen

@Composable
fun MainNavigation(request: NavKey?, onboarding: Onboarding, onRequestHandled: () -> Unit) {
  val backStack = rememberNavBackStack(Conversations)
  val context = LocalContext.current
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(registered) { if (registered) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { Cloud.followLive(context) } }
  // Anything that changes this phone's SMS shows, also what another app did.
  LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { SmsRepository(context).changes().collect { Cloud.notifyChanged() } } }
  // The selected drawer view is remembered across starts (core:ui SidebarController).
  val view by Cloud.sidebar.selected.collectAsStateWithLifecycle()

  // Deep links from notifications / other apps.
  LaunchedEffect(request) {
    if (request != null) {
      backStack.closeAll()
      backStack.add(request)
      onRequestHandled()
    }
  }

  val openHit: (CocoItem) -> Unit = { hit ->
    val r = SmsRef.of(context, hit)
    backStack.add(Chat(r.lineId, r.addressKey, r.address))
  }
  NavDisplay(
    backStack = backStack,
    onBack = { backStack.close(backStack.last()) },
    entryProvider = entryProvider {
      entry<Conversations> {
        HomeScreen(
          view = view,
          onSelectView = { Cloud.sidebar.select(it) },
          onOpen = { c, fromView ->
            if (fromView == "drafts") backStack.add(NewMessage(c.address, c.draft.orEmpty(), c.lineId))
            else {
              if (fromView != "trash") Cloud.markOpened(context, c)
              backStack.add(Chat(c.lineId, c.addressKey, c.address, trash = fromView == "trash"))
            }
          },
          onCompose = { backStack.add(NewMessage()) },
          onSettings = { backStack.add(Settings()) },
          onSync = { backStack.add(Account) },
          onSetUp = { backStack.add(SetUp) },
          onAddPhone = { backStack.add(AddPhone) },
          onScheduled = { backStack.add(ShowScheduled) },
          onOpenHit = openHit,
        )
      }
      entry<Chat> { key ->
        // Without an account there are no lines: one left open from before is this phone's chat with that contact.
        ConversationView(
          if (registered) key.lineId else PHONE, key.addressKey, key.address,
          onClose = { backStack.close(key) }, onSettings = { backStack.add(Settings(SettingsGroups.TRANSLATION)) }, onSetUp = { backStack.add(SetUp) }, trash = key.trash,
        )
      }
      entry<NewMessage> { key ->
        ComposeScreen(
          initialAddress = key.address,
          initialBody = key.body,
          initialLine = key.lineId,
          onBack = { backStack.close(key) },
          onSent = { lineId, addressKey, address ->
            backStack.close(key)
            backStack.add(Chat(lineId, addressKey, address))
          },
        )
      }
      entry<ShowScheduled> { ScheduledScreen(onBack = { backStack.close(ShowScheduled) }) }
      entry<SetUp> { SetUpPage(onboarding, onClose = { backStack.close(SetUp) }) }
      entry<AddPhone> { AddPhoneScreen(onBack = { backStack.close(AddPhone) }) }
      entry<Settings> { key -> SettingsScreen(key.group, onBack = { backStack.close(key) }, onAccount = { backStack.add(Account) }, onSetUp = { backStack.add(SetUp) }) }
      entry<Account> {
        AccountPage(
          onboarding, onBack = { backStack.close(Account) }, what = KEPT_HERE,
          onSignOut = { remove -> Cloud.disconnect(context, remove) },
          unsent = { Cloud.changes.value.isNotEmpty() },
        )
      }
    },
  )
}

package app.coco.birthday

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.birthday.ui.EditPersonScreen
import app.coco.birthday.ui.HomeScreen
import app.coco.birthday.ui.LocalData
import app.coco.birthday.ui.PersonScreen
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.SyncScreen
import app.coco.core.cloud.ownServer
import kotlinx.serialization.Serializable

/** The tabs. */
@Serializable data object Home : NavKey

@Serializable data class Person(val personId: String) : NavKey

/** The Coco account, from Settings. */
@Serializable data object Account : NavKey

/** Turning on sync, from Settings. */
@Serializable data object Sync : NavKey

/** A new person ([starred] from the start when added on the Starred tab) or, with [personId], an existing one. */
@Serializable data class EditPerson(val personId: String? = null, val starred: Boolean = false) : NavKey

@Composable
fun MainNavigation() {
  val backStack = rememberNavBackStack(Home)
  val data = LocalData.current
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> {
        HomeScreen(
          onOpen = { backStack.add(Person(it.id!!)) },
          onAdd = { starred -> backStack.add(EditPerson(starred = starred)) },
          onAccount = { backStack.add(Account) },
          onSync = { backStack.add(Sync) },
        )
      }
      entry<Account> {
        CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = data.signOut, what = "birthdays", ownServer = ownServer(data.cloud))
      }
      entry<Sync> { SyncScreen(CocoAuth.account, BirthdayBrand.appName, "your birthdays", data.cloud!!, onBack = back, onDone = back) }
      entry<Person> { key -> PersonScreen(key.personId, onEdit = { backStack.add(EditPerson(key.personId)) }, onBack = back) }
      entry<EditPerson> { key -> EditPersonScreen(key.personId, key.starred, onBack = back) }
    },
  )
}

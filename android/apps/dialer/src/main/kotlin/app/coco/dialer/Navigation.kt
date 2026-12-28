package app.coco.dialer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudSync
import app.coco.core.onboarding.AccountPage
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.close
import app.coco.core.ui.closeAll
import app.coco.dialer.call.dial
import app.coco.dialer.call.dialVoicemail
import app.coco.dialer.call.isEmergency
import app.coco.dialer.call.sendSecretCode
import app.coco.dialer.data.Card
import app.coco.dialer.data.Entry
import app.coco.dialer.ui.CONTACTS
import app.coco.dialer.ui.ChooseScreen
import app.coco.dialer.ui.DialerOnboarding
import app.coco.dialer.ui.EditPersonScreen
import app.coco.dialer.ui.ForPhone
import app.coco.dialer.ui.HomeScreen
import app.coco.dialer.ui.KEYPAD
import app.coco.dialer.ui.Paths
import app.coco.dialer.ui.PersonScreen
import kotlinx.serialization.Serializable

/** The tabs. */
@Serializable data object Home : NavKey

@Serializable data class PersonPage(val id: Long) : NavKey

/** A new contact or [id], with what is known of it already. */
@Serializable data class EditPage(val id: Long? = null, val start: Card = Card()) : NavKey

/** Which contact gets [start]. */
@Serializable data class ChoosePage(val start: Card) : NavKey

/** The account and sync, from Settings. */
@Serializable data object Account : NavKey

/** What another app or the phone asked this one to show. */
sealed interface Wanted {
  data class Number(val number: String) : Wanted
  data object Recents : Wanted
  data object Contacts : Wanted
  data class Person(val id: Long) : Wanted
  data class New(val card: Card) : Wanted
  data class AddTo(val card: Card) : Wanted
}

@Composable
fun MainNavigation(wanted: Wanted? = null, onShown: () -> Unit = {}, call: ((String) -> Unit)? = null) {
  val context = LocalContext.current
  val backStack = rememberNavBackStack(Home)
  var tab by rememberSaveable { mutableIntStateOf(KEYPAD) }
  var typed by rememberSaveable { mutableStateOf("") }
  val place: (String) -> Unit = {
    (call ?: { number -> dial(context, number) })(it)
    typed = ""
  }
  // Whom to call once that is allowed; null is the voicemail.
  var calling by rememberSaveable { mutableStateOf<String?>(null) }
  val start = rememberAccess(ForPhone) { calling?.let(place) ?: dialVoicemail(context) }
  val phone: (String) -> Unit = {
    if (isEmergency(context, it)) place(it)
    else {
      calling = it
      start()
    }
  }

  LaunchedEffect(wanted) {
    if (wanted == null) return@LaunchedEffect
    backStack.closeAll()
    when (wanted) {
      // Only typed in: calling is the person's tap.
      is Wanted.Number -> {
        tab = KEYPAD
        typed = wanted.number
      }
      Wanted.Recents -> {
        tab = KEYPAD
        typed = ""
      }
      Wanted.Contacts -> tab = CONTACTS
      is Wanted.Person -> backStack.add(PersonPage(wanted.id))
      is Wanted.New -> backStack.add(EditPage(start = wanted.card))
      is Wanted.AddTo -> backStack.add(ChoosePage(wanted.card))
    }
    onShown()
  }

  fun known(number: String) = if (number.isEmpty()) Card() else Card(phones = listOf(Entry(number, "Mobile")))
  val paths = Paths(
    openPerson = { backStack.add(PersonPage(it.id)) },
    add = { backStack.add(EditPage(start = known(it))) },
    addToContact = { backStack.add(ChoosePage(known(it))) },
    account = { backStack.add(Account) },
    call = phone,
    voicemail = {
      calling = null
      start()
    },
  )
  NavDisplay(
    backStack = backStack,
    onBack = { backStack.close(backStack.last()) },
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(tab, { tab = it }, typed, { typed = if (sendSecretCode(context, it)) "" else it }, paths) }
      entry<PersonPage> { key -> PersonScreen(key.id, onEdit = { backStack.add(EditPage(key.id)) }, onCall = phone, onBack = { backStack.close(key) }) }
      entry<EditPage> { key ->
        EditPersonScreen(key.id, key.start, onBack = { backStack.close(key) }, onSaved = { id ->
          backStack.close(key)
          // A new one is shown; an old one is where it was edited from, or was chosen for a number.
          if (id != null && backStack.lastOrNull() != PersonPage(id)) {
            typed = ""
            backStack.add(PersonPage(id))
          }
        })
      }
      entry<ChoosePage> { key ->
        ChooseScreen(onBack = { backStack.close(key) }, onChosen = {
          backStack.close(key)
          backStack.add(EditPage(it.id, key.start))
        })
      }
      entry<Account> {
        // The contacts are the phone's: signing out leaves them there, without a question.
        AccountPage(DialerOnboarding, onBack = { backStack.close(Account) }, onSignOut = {
          CocoAuth.account.signOut()
          CloudSync.shared.forget()
        })
      }
    },
  )
}

package app.coco.birthday

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.birthday.ui.ContactImportOffer
import app.coco.birthday.ui.LocalData
import app.coco.birthday.ui.LocalMessages
import app.coco.birthday.ui.rememberMessages
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = BirthdayApp.of(this)
    setContent {
      CocoTheme(BirthdayBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(BirthdayBrand.appName)
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          when {
            state !is AccountState.SignedIn -> CocoSignInScreen(CocoAuth.account, BirthdayBrand.appName, onSignedIn = {})
            else -> CompositionLocalProvider(LocalData provides app.data, LocalMessages provides rememberMessages()) {
              var asked by rememberSaveable { mutableStateOf(false) }
              val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true }
              // Contacts: names are looked up in them as you type, and a birthday can be written back. What is declined is not used.
              LaunchedEffect(Unit) {
                if (!asked) permissions.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
              }
              MainNavigation()
              // After the system's question, not under it.
              if (asked) ContactImportOffer()
            }
          }
        }
      }
    }
  }
}

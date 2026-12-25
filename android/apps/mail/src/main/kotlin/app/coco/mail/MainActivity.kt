package app.coco.mail

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import app.coco.core.ai.TranslationSettingsSection
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.NotificationSetupScreen
import app.coco.core.ui.PushRequestPrompt
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import kotlinx.coroutines.launch

/** The mail that [i] asks to have written, without its files; null when it is about something else. */
fun askedToWrite(i: Intent): Draft? {
    val shared = i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE
    if (!shared && i.action != Intent.ACTION_SENDTO && i.action != Intent.ACTION_VIEW) return null
    val link = parseMailto(i.dataString)
    if (link == null && !shared) return null
    val d = link ?: Draft(id = newDraftId())
    fun people(extra: String, there: String) = there.ifBlank { i.getStringArrayExtra(extra)?.joinToString(", ") ?: i.getStringExtra(extra).orEmpty() }
    return d.copy(
        to = people(Intent.EXTRA_EMAIL, d.to), cc = people(Intent.EXTRA_CC, d.cc), bcc = people(Intent.EXTRA_BCC, d.bcc),
        subject = d.subject.ifBlank { i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().replace(Regex("[\r\n]+"), " ") },
        text = d.text.ifBlank { i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty() },
    )
}

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        vm.handleDeepLink(intent.dataString)
        handlePush(intent)
        handleWrite(intent)
    }

    /** Another app wants a mail written: a mailto: link, or something it shares. */
    private fun handleWrite(i: Intent?) {
        val draft = askedToWrite(i ?: return) ?: return
        val files = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        lifecycleScope.launch {
            val (ready, problem) = withFiles(this@MainActivity, draft, files)
            problem?.let { vm.error = it }
            vm.write(ready)
        }
    }

    private fun handlePush(i: Intent?) {
        val id = i?.getStringExtra(EXTRA_MESSAGE) ?: return
        vm.openFromPush(i.getIntExtra(EXTRA_ACCOUNT, 0), id, i.getStringExtra(EXTRA_FROM), i.getStringExtra(EXTRA_SUBJECT), i.getLongExtra(EXTRA_DATE, 0L))
        i.removeExtra(EXTRA_MESSAGE)
    }

    override fun onStart() {
        super.onStart()
        AppForeground.on = true
        CocoPush.start(this) // Android may have refused it while the app was closed
    }
    override fun onStop() { AppForeground.on = false; super.onStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) { vm.handleDeepLink(intent?.dataString); handlePush(intent); handleWrite(intent) }
        setContent {
            CocoTheme(MailBrand) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    UnseenCrashDialog(MailBrand.appName)
                    NewVersionDialog(MailBrand.appName)
                    App(vm)
                }
            }
        }
    }
}

@Composable
fun App(vm: AppViewModel) {
    // Live updates over /ws only while the app is on screen.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(vm.signedIn) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.startLive()
            try { kotlinx.coroutines.awaitCancellation() } finally { vm.stopLive() }
        }
    }
    // How notifications arrive is chosen at the first start, before signing in (once, after an update, too).
    var notificationsChosen by remember { mutableStateOf(CocoPush.choice.value != null) }
    if (!notificationsChosen) {
        NotificationSetupScreen(NOTIFICATIONS_ABOUT, onDone = { notificationsChosen = true })
        return
    }
    if (!vm.signedIn) {
        // The shared Coco Auth sign-in (core:auth): username + password, then a code if the account has 2FA.
        CocoSignInScreen(
            account = vm.account,
            appName = MailBrand.appName,
            onSignedIn = { vm.onSignedIn() },
            intro = vm.error,
        )
        return
    }
    val ctx = LocalContext.current
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (!CocoNotifier.canPost(ctx)) askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS) }

    NavDisplay(
        backStack = vm.backStack,
        onBack = { vm.back() },
        entryProvider = entryProvider {
            // The prompt belongs to the list, as in Messenger: Settings asks by itself, and two dialogs would stack up.
            entry<Route.Inbox> { PushRequestPrompt(); ListScreen(vm) }
            entry<Route.Detail> { DetailScreen(vm, it.item) }
            entry<Route.Compose> { ComposeScreen(vm, it.draft) }
            entry<Route.CocoAccount> { CocoAccountScreen(vm.account, onBack = { vm.back() }, onSignOut = { vm.logout() }) }
            entry<Route.TranslationSettings> { SettingsScaffold(onBack = { vm.back() }) { TranslationSettingsSection(Mail.translation) } }
            entry<Route.AddAccount> { AddAccountScreen(vm) }
            entry<Route.AddDomain> { AddDomainScreen(vm) }
            entry<Route.Aliases> { AliasesScreen(vm, it.account) }
            entry<Route.Proton> { ProtonScreen(vm, it.email) }
            entry<Route.Imap> { ImapScreen(vm, it.email) }
        },
    )
}
